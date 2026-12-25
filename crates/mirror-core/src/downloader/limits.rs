//! Download slots (how many titles transfer at once) and connection limits (how many requests
//! those titles share).

use std::collections::HashMap;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use tokio::sync::{oneshot, OwnedSemaphorePermit, Semaphore};
use tokio::time::Instant;

pub(super) const MAX_CONCURRENT_DOWNLOADS: usize = 6;
/// Segment requests in flight for a single download.
pub(super) const CONNECTIONS_PER_DOWNLOAD: usize = 12;
const TOTAL_CONNECTIONS: usize = 24;
const HOST_CONNECTIONS: usize = 24;
const MIN_HOST_CONNECTIONS: usize = 2;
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
}

pub(super) struct ConnectionPermit {
    _host: OwnedSemaphorePermit,
    _total: OwnedSemaphorePermit,
}

impl ConnectionLimits {
    pub fn new() -> Self {
        Self {
            total: Arc::new(Semaphore::new(TOTAL_CONNECTIONS)),
            hosts: Mutex::new(HashMap::new()),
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
            let host_permit = sem.acquire_owned().await.expect("host semaphore stays open");
            let total = Arc::clone(&self.total)
                .acquire_owned()
                .await
                .expect("connection semaphore stays open");
            let paused = lock(&self.hosts)
                .get(host)
                .is_some_and(|st| st.resume_at > Instant::now());
            if !paused {
                return ConnectionPermit {
                    _host: host_permit,
                    _total: total,
                };
            }
        }
    }

    pub fn succeeded(&self, host: &str) {
        let mut hosts = lock(&self.hosts);
        let Some(st) = hosts.get_mut(host) else { return };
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
