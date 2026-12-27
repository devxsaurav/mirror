//! Download slots (how many titles transfer at once) and connection limits (how many requests
//! those titles share).

use std::collections::HashMap;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex, OnceLock};
use std::time::Duration;

use tokio::sync::{oneshot, Notify, OwnedSemaphorePermit, Semaphore};
use tokio::time::Instant;

pub(super) const MAX_CONCURRENT_DOWNLOADS: usize = 6;
/// Segment requests in flight for a single download.
pub(super) const CONNECTIONS_PER_DOWNLOAD: usize = 12;
const TOTAL_CONNECTIONS: usize = 24;
const HOST_CONNECTIONS: usize = 24;
const MIN_HOST_CONNECTIONS: usize = 2;
/// Requests all downloads may have in flight while something is playing.
const PLAYBACK_CONNECTIONS: usize = 8;
/// How often a request held back for playback checks whether playback has ended.
const PLAYBACK_POLL: Duration = Duration::from_millis(250);
/// Successful requests needed before a throttled host regains one connection.
const RECOVERY_SUCCESSES: usize = 8;
const MAX_COOLDOWN: Duration = Duration::from_secs(60);

fn lock<T>(m: &Mutex<T>) -> std::sync::MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

// ---------------------------------------------------------------------------
// Download slots
// ---------------------------------------------------------------------------

struct Waiter {
    id: String,
    tx: oneshot::Sender<SlotGuard>,
}

struct SlotState {
    max: usize,
    active: usize,
    waiting: Vec<Waiter>,
}

/// First-come-first-served slots whose limit can change and whose queue can be reordered.
pub(super) struct SlotQueue {
    state: Mutex<SlotState>,
}

pub(super) struct SlotGuard {
    queue: Arc<SlotQueue>,
    armed: bool,
}

impl Drop for SlotGuard {
    fn drop(&mut self) {
        if self.armed {
            lock(&self.queue.state).active -= 1;
            self.queue.grant();
        }
    }
}

impl SlotQueue {
    pub fn new(max: usize) -> Arc<Self> {
        Arc::new(Self {
            state: Mutex::new(SlotState {
                max: max.clamp(1, MAX_CONCURRENT_DOWNLOADS),
                active: 0,
                waiting: Vec::new(),
            }),
        })
    }

    pub fn set_max(self: &Arc<Self>, max: usize) {
        lock(&self.state).max = max.clamp(1, MAX_CONCURRENT_DOWNLOADS);
        self.grant();
    }

    /// Waits for a slot. Dropping the future leaves the queue.
    pub async fn acquire(self: &Arc<Self>, id: &str) -> Option<SlotGuard> {
        let (tx, rx) = oneshot::channel();
        lock(&self.state).waiting.push(Waiter {
            id: id.to_string(),
            tx,
        });
        self.grant();
        rx.await.ok()
    }

    /// Moves a waiting download to the front of the queue.
    pub fn prioritize(&self, id: &str) -> bool {
        let mut st = lock(&self.state);
        let Some(pos) = st.waiting.iter().position(|w| w.id == id) else {
            return false;
        };
        let w = st.waiting.remove(pos);
        st.waiting.insert(0, w);
        true
    }

    fn grant(self: &Arc<Self>) {
        loop {
            let waiter = {
                let mut st = lock(&self.state);
                if st.active >= st.max || st.waiting.is_empty() {
                    return;
                }
                st.active += 1;
                st.waiting.remove(0)
            };
            let guard = SlotGuard {
                queue: Arc::clone(self),
                armed: true,
            };
            if let Err(mut unused) = waiter.tx.send(guard) {
                // The waiter went away (paused or cancelled): hand the slot on without recursing.
                unused.armed = false;
                lock(&self.state).active -= 1;
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Connections
// ---------------------------------------------------------------------------

struct HostState {
    limit: usize,
    successes: usize,
    strikes: u32,
    resume_at: Instant,
    sem: Arc<Semaphore>,
}

impl HostState {
    fn new() -> Self {
        Self {
            limit: HOST_CONNECTIONS,
            successes: 0,
            strikes: 0,
            resume_at: Instant::now(),
            sem: Arc::new(Semaphore::new(HOST_CONNECTIONS)),
        }
    }
}

/// Connection budget shared by every download, with per-host backoff when a server pushes back.
pub(super) struct ConnectionLimits {
    total: Arc<Semaphore>,
    hosts: Mutex<HashMap<String, HostState>>,
    gate: Arc<Gate>,
    playback: OnceLock<Box<dyn Fn() -> bool + Send + Sync>>,
}

/// Counts requests in flight, so the budget can shrink during playback.
#[derive(Default)]
struct Gate {
    active: AtomicUsize,
    released: Notify,
}

struct ActivePermit(Arc<Gate>);

impl Drop for ActivePermit {
    fn drop(&mut self) {
        self.0.active.fetch_sub(1, Ordering::AcqRel);
        self.0.released.notify_waiters();
    }
}

pub(super) struct ConnectionPermit {
    _host: OwnedSemaphorePermit,
    _total: OwnedSemaphorePermit,
    _active: ActivePermit,
}

impl ConnectionLimits {
    pub fn new() -> Self {
        Self {
            total: Arc::new(Semaphore::new(TOTAL_CONNECTIONS)),
            hosts: Mutex::new(HashMap::new()),
            gate: Arc::default(),
            playback: OnceLock::new(),
        }
    }

    /// Sets how to tell whether something is playing. Only the first call counts.
    pub fn set_playback_probe(&self, probe: impl Fn() -> bool + Send + Sync + 'static) {
        let _ = self.playback.set(Box::new(probe));
    }

    pub fn playback_active(&self) -> bool {
        self.playback.get().is_some_and(|probe| probe())
    }

    /// Waits until the request fits the current budget. Requests already running are left alone.
    async fn activate(&self) -> ActivePermit {
        loop {
            // Created before the check so a release in between isn't missed.
            let released = self.gate.released.notified();
            let cap = if self.playback_active() {
                PLAYBACK_CONNECTIONS
            } else {
                TOTAL_CONNECTIONS
            };
            let active = self.gate.active.load(Ordering::Acquire);
            if active < cap {
                if self
                    .gate
                    .active
                    .compare_exchange_weak(active, active + 1, Ordering::AcqRel, Ordering::Acquire)
                    .is_ok()
                {
                    return ActivePermit(Arc::clone(&self.gate));
                }
                continue;
            }
            let _ = tokio::time::timeout(PLAYBACK_POLL, released).await;
        }
    }

    pub async fn acquire(&self, host: &str) -> ConnectionPermit {
        loop {
            let (sem, resume_at) = {
                let mut hosts = lock(&self.hosts);
                let st = hosts.entry(host.to_string()).or_insert_with(HostState::new);
                (Arc::clone(&st.sem), st.resume_at)
            };
            if resume_at > Instant::now() {
                tokio::time::sleep_until(resume_at).await;
                continue;
            }
            // Host first, so a slow host never sits on part of the shared budget while waiting.
            let host_permit = sem
                .acquire_owned()
                .await
                .expect("host semaphore stays open");
            let total = Arc::clone(&self.total)
                .acquire_owned()
                .await
                .expect("connection semaphore stays open");
            let active = self.activate().await;
            let paused = lock(&self.hosts)
                .get(host)
                .is_some_and(|st| st.resume_at > Instant::now());
            if !paused {
                return ConnectionPermit {
                    _host: host_permit,
                    _total: total,
                    _active: active,
                };
            }
        }
    }

    pub fn succeeded(&self, host: &str) {
        let mut hosts = lock(&self.hosts);
        let Some(st) = hosts.get_mut(host) else {
            return;
        };
        st.strikes = 0;
        if st.limit >= HOST_CONNECTIONS {
            return;
        }
        st.successes += 1;
        if st.successes >= RECOVERY_SUCCESSES {
            st.successes = 0;
            st.limit += 1;
            st.sem.add_permits(1);
        }
    }

    /// Halves the host's connections and pauses it, honouring `Retry-After` when given.
    pub fn throttled(&self, host: &str, retry_after: Option<Duration>) {
        let mut hosts = lock(&self.hosts);
        let st = hosts.entry(host.to_string()).or_insert_with(HostState::new);
        let now = Instant::now();
        if st.resume_at > now {
            // Requests already in flight report the same event; count it once.
            return;
        }
        let base = if cfg!(test) { 5 } else { 500 };
        let backoff = Duration::from_millis(base << st.strikes.min(6));
        st.strikes += 1;
        st.successes = 0;
        st.resume_at = now + retry_after.unwrap_or(backoff).min(MAX_COOLDOWN);
        let target = (st.limit / 2).max(MIN_HOST_CONNECTIONS);
        let remove = st.limit - target;
        st.limit = target;
        let sem = Arc::clone(&st.sem);
        let now_free = sem.available_permits().min(remove);
        if let Ok(p) = Arc::clone(&sem).try_acquire_many_owned(now_free as u32) {
            p.forget();
        }
        let owed = remove - now_free;
        if owed > 0 {
            tokio::spawn(async move {
                if let Ok(p) = sem.acquire_many_owned(owed as u32).await {
                    p.forget();
                }
            });
        }
    }
}

// ---------------------------------------------------------------------------
// MP4 range pacing
// ---------------------------------------------------------------------------

const MP4_RANGES_MIN: usize = 4;
const MP4_RANGES_MAX: usize = 8;
const MP4_RANGES_STEP: usize = 2;
/// Bytes that must still be left for extra ranges to be worth trying.
const MP4_LARGE_REMAINDER: u64 = 256 * 1024 * 1024;
/// Length of one throughput measurement.
const PACE_WINDOW: Duration = Duration::from_secs(3);
/// Throughput gain that justifies keeping extra ranges.
const PACE_MIN_GAIN: f64 = 1.1;

/// Picks how many ranges one MP4 transfer requests at once. It starts low, tries more only on a
/// large remainder, and keeps them only if measured throughput rose.
pub(super) struct RangePacer {
    total: u64,
    target: usize,
    /// Start time and byte count of the running measurement; `None` while ramping up.
    mark: Option<(Instant, u64)>,
    ramp_from: Option<Instant>,
    /// Throughput at the previous target, once measured.
    previous: Option<f64>,
    setbacks: u32,
    settled: bool,
}

impl RangePacer {
    pub fn new(total: u64) -> Self {
        Self {
            total,
            target: MP4_RANGES_MIN,
            mark: None,
            ramp_from: None,
            previous: None,
            setbacks: 0,
            settled: false,
        }
    }

    pub fn target(&self) -> usize {
        self.target
    }

    fn restart(&mut self) {
        self.mark = None;
        self.ramp_from = None;
    }

    /// Takes the bytes written so far and the number of failed or throttled requests so far.
    pub fn observe(&mut self, now: Instant, bytes: u64, setbacks: u32, playing: bool) {
        if setbacks > self.setbacks {
            // The server or the link is struggling: fall back and stay there.
            self.setbacks = setbacks;
            self.target = MP4_RANGES_MIN;
            self.settled = true;
        }
        if playing {
            // Measurements taken beside a player say nothing about the link.
            if !self.settled {
                self.target = MP4_RANGES_MIN;
                self.previous = None;
                self.restart();
            }
            return;
        }
        if self.settled {
            return;
        }
        let Some((at, from)) = self.mark else {
            // Let new connections get up to speed before measuring.
            let since = *self.ramp_from.get_or_insert(now);
            if now.duration_since(since) >= PACE_WINDOW {
                self.mark = Some((now, bytes));
            }
            return;
        };
        let elapsed = now.duration_since(at);
        if elapsed < PACE_WINDOW {
            return;
        }
        let rate = bytes.saturating_sub(from) as f64 / elapsed.as_secs_f64();
        if rate <= 0.0 {
            self.restart();
            return;
        }
        if self.previous.is_some_and(|p| rate < p * PACE_MIN_GAIN) {
            self.target -= MP4_RANGES_STEP;
            self.settled = true;
        } else if self.target >= MP4_RANGES_MAX {
            self.settled = true;
        } else if self.total.saturating_sub(bytes) >= MP4_LARGE_REMAINDER {
            self.previous = Some(rate);
            self.target += MP4_RANGES_STEP;
            self.restart();
        } else {
            self.settled = true;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn slots_follow_limit_changes_and_priority() {
        let q = SlotQueue::new(1);
        let first = q.acquire("a").await.unwrap();
        let spawn = |id: &'static str| {
            let q = Arc::clone(&q);
            tokio::spawn(async move { (id, q.acquire(id).await.unwrap()) })
        };
        let b = spawn("b");
        tokio::task::yield_now().await;
        let c = spawn("c");
        tokio::task::yield_now().await;
        assert!(q.prioritize("c"));
        assert!(!q.prioritize("missing"));
        drop(first);
        let (_, held) = c.await.unwrap();
        assert!(!b.is_finished());
        q.set_max(2);
        b.await.unwrap();
        drop(held);
        assert_eq!(lock(&q.state).active, 0);
    }

    #[tokio::test]
    async fn abandoned_waiter_does_not_leak_a_slot() {
        let q = SlotQueue::new(1);
        let held = q.acquire("a").await.unwrap();
        let waiting = tokio::spawn({
            let q = Arc::clone(&q);
            async move { q.acquire("b").await.is_some() }
        });
        tokio::task::yield_now().await;
        waiting.abort();
        let _ = waiting.await;
        drop(held);
        tokio::time::timeout(Duration::from_secs(1), q.acquire("c"))
            .await
            .unwrap()
            .unwrap();
    }

    #[tokio::test]
    async fn playback_shrinks_the_budget_until_it_ends() {
        let net = Arc::new(ConnectionLimits::new());
        let playing = Arc::new(std::sync::atomic::AtomicBool::new(true));
        let flag = Arc::clone(&playing);
        net.set_playback_probe(move || flag.load(Ordering::Relaxed));
        let mut held = Vec::new();
        for _ in 0..PLAYBACK_CONNECTIONS {
            held.push(net.acquire("cdn").await);
        }
        let wait = Duration::from_millis(50);
        assert!(tokio::time::timeout(wait, net.acquire("cdn"))
            .await
            .is_err());
        // The cancelled wait must not have taken any budget.
        held.pop();
        held.push(
            tokio::time::timeout(wait, net.acquire("cdn"))
                .await
                .unwrap(),
        );
        let next = tokio::spawn({
            let net = Arc::clone(&net);
            async move { net.acquire("other").await }
        });
        tokio::time::sleep(wait).await;
        assert!(!next.is_finished());
        playing.store(false, Ordering::Relaxed);
        tokio::time::timeout(Duration::from_secs(2), next)
            .await
            .unwrap()
            .unwrap();
    }

    const MIB: u64 = 1024 * 1024;

    /// Runs one ramp-up and one measurement at `rate` bytes per second.
    fn measure(p: &mut RangePacer, now: &mut Instant, bytes: &mut u64, rate: u64) {
        p.observe(*now, *bytes, 0, false);
        for _ in 0..2 {
            *now += PACE_WINDOW;
            *bytes += rate * PACE_WINDOW.as_secs();
            p.observe(*now, *bytes, 0, false);
        }
    }

    #[test]
    fn ranges_grow_only_while_throughput_does() {
        let (mut now, mut bytes) = (Instant::now(), 0);
        let mut p = RangePacer::new(4096 * MIB);
        assert_eq!(p.target(), 4);
        measure(&mut p, &mut now, &mut bytes, 10 * MIB);
        assert_eq!(p.target(), 6);
        measure(&mut p, &mut now, &mut bytes, 15 * MIB);
        assert_eq!(p.target(), 8);
        measure(&mut p, &mut now, &mut bytes, 15 * MIB);
        assert_eq!(p.target(), 6);
        measure(&mut p, &mut now, &mut bytes, 40 * MIB);
        assert_eq!(p.target(), 6);
    }

    #[test]
    fn small_transfers_setbacks_and_playback_stay_at_the_floor() {
        let (mut now, mut bytes) = (Instant::now(), 0);
        let mut small = RangePacer::new(128 * MIB);
        measure(&mut small, &mut now, &mut bytes, MIB);
        assert_eq!(small.target(), 4);

        let mut p = RangePacer::new(4096 * MIB);
        measure(&mut p, &mut now, &mut bytes, 10 * MIB);
        p.observe(now, bytes, 0, true);
        assert_eq!(p.target(), 4);
        measure(&mut p, &mut now, &mut bytes, 10 * MIB);
        assert_eq!(p.target(), 6);
        p.observe(now, bytes, 1, false);
        assert_eq!(p.target(), 4);
        measure(&mut p, &mut now, &mut bytes, 40 * MIB);
        assert_eq!(p.target(), 4);
    }

    #[tokio::test]
    async fn throttling_halves_a_host_once_and_recovers() {
        let net = ConnectionLimits::new();
        drop(net.acquire("cdn").await);
        net.throttled("cdn", None);
        net.throttled("cdn", None);
        assert_eq!(lock(&net.hosts)["cdn"].limit, HOST_CONNECTIONS / 2);
        drop(net.acquire("cdn").await);
        for _ in 0..RECOVERY_SUCCESSES {
            net.succeeded("cdn");
        }
        assert_eq!(lock(&net.hosts)["cdn"].limit, HOST_CONNECTIONS / 2 + 1);
    }
}
