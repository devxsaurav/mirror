export interface FriendlyError {
  summary: string;
  detail: string;
}

/**
 * Maps raw HTTP, network, or backend errors into plain viewer-facing copy
 * while keeping the original message behind an optional "Show details" toggle.
 */
export function formatUserError(
  raw: unknown,
  fallback = "Something went wrong. Please try again.",
): FriendlyError {
  const detail = (raw instanceof Error ? raw.message : String(raw ?? "")).trim();
  if (!detail) return { summary: fallback, detail: "" };

  const lower = detail.toLowerCase();

  if (lower.includes("no_token") || lower.includes("session expired") || lower.includes("user token")) {
    return {
      summary: "Verification needed before playback.",
      detail,
    };
  }

  if (
    lower.includes("403") ||
    lower.includes("410") ||
    lower.includes("forbidden") ||
    lower.includes("not responding") ||
    lower.includes("502") ||
    lower.includes("503") ||
    lower.includes("504")
  ) {
    return {
      summary: "This source isn't responding. Try again.",
      detail,
    };
  }

  if (lower.includes("404") || lower.includes("not found")) {
    return {
      summary: "This title isn't available right now.",
      detail,
    };
  }

  if (
    lower.includes("timed out") ||
    lower.includes("timeout") ||
    lower.includes("deadline")
  ) {
    return {
      summary: "This took too long to respond. Try again.",
      detail,
    };
  }

  if (
    lower.includes("network") ||
    lower.includes("failed to fetch") ||
    lower.includes("dns") ||
    lower.includes("connection") ||
    lower.includes("offline") ||
    lower.includes("unreachable")
  ) {
    return {
      summary: "Check your connection and try again.",
      detail,
    };
  }

  if (lower.includes("encrypted") || lower.includes("byte-range")) {
    return {
      summary: "This video format can't be saved offline on this device.",
      detail,
    };
  }

  return { summary: fallback, detail };
}
