export function viewerError(
  raw: unknown,
  fallback = "Something went wrong. Try again.",
): string {
  const text = String(raw ?? "").trim();
  if (!text) return fallback;
  const lower = text.toLowerCase();

  if (
    lower.includes("no_token") ||
    lower.includes("no valid usertoken") ||
    lower.includes("session expired") ||
    lower.includes("stream token expired") ||
    lower.includes("otp") ||
    lower.includes("http 401") ||
    lower.includes("unauthorized")
  ) {
    return "Playback verification needed. Verify to continue.";
  }

  if (
    lower.includes("timed out") ||
    lower.includes("timeout") ||
    lower.includes("dns") ||
    lower.includes("connection refused") ||
    lower.includes("failed to fetch") ||
    lower.includes("network") ||
    lower.includes("offline") ||
    lower.includes("connect error") ||
    lower.includes("error sending request")
  ) {
    return "Couldn't connect. Check your internet and try again.";
  }

  if (lower.includes("http 429") || lower.includes("rate limit") || lower.includes("too many requests")) {
    return "Too many requests right now. Wait a moment and try again.";
  }

  if (lower.includes("http 404") || lower.includes("not found")) {
    return "This title isn't available right now.";
  }

  if (
    lower.includes("http 403") ||
    lower.includes("http 410") ||
    lower.includes("http 500") ||
    lower.includes("http 502") ||
    lower.includes("http 503") ||
    lower.includes("http 504") ||
    lower.includes("internal server error") ||
    lower.includes("bad gateway") ||
    lower.includes("service unavailable")
  ) {
    return "This source isn't responding right now. Try again.";
  }

  if (/ENOSPC|no space left|disk full/i.test(text)) {
    return "Storage is full. Free some space and try again.";
  }
  return fallback;
}
