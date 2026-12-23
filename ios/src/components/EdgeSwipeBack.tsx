import { useRef, useState, type ReactNode } from "react";

interface EdgeSwipeBackProps {
  onBack: () => void;
  children: ReactNode;
  className?: string;
  hidden?: boolean;
}

const EDGE_THRESHOLD_PX = 24;
const COMMIT_DISTANCE_PX = 84;
const COMMIT_VELOCITY_PX_PER_MS = 0.35;

/**
 * Adds a native-feeling left-edge swipe-to-go-back gesture on iOS overlays.
 * Uses GPU-only `translate3d` transforms and respects `prefers-reduced-motion`.
 */
export function EdgeSwipeBack({ onBack, children, hidden = false, className = "" }: EdgeSwipeBackProps) {
  const containerRef = useRef<HTMLDivElement | null>(null);
  const startXRef = useRef<number | null>(null);
  const startYRef = useRef<number | null>(null);
  const startTimeRef = useRef<number>(0);
  const trackingRef = useRef(false);
  const lockedHorizontalRef = useRef(false);
  const [dragX, setDragX] = useState(0);
  const [dragging, setDragging] = useState(false);

  const resetGesture = () => {
    startXRef.current = null;
    startYRef.current = null;
    trackingRef.current = false;
    lockedHorizontalRef.current = false;
    setDragging(false);
    setDragX(0);
  };

  const handleTouchStart = (e: React.TouchEvent) => {
    if (e.touches.length !== 1) {
      resetGesture();
      return;
    }
    const touch = e.touches[0];
    if (touch.clientX > EDGE_THRESHOLD_PX) return;
    startXRef.current = touch.clientX;
    startYRef.current = touch.clientY;
    startTimeRef.current = performance.now();
    trackingRef.current = true;
    lockedHorizontalRef.current = false;
  };

  const handleTouchMove = (e: React.TouchEvent) => {
    if (!trackingRef.current || startXRef.current === null || startYRef.current === null) return;
    if (e.touches.length !== 1) {
      resetGesture();
      return;
    }
    const dx = e.touches[0].clientX - startXRef.current;
    const dy = e.touches[0].clientY - startYRef.current;
    if (!lockedHorizontalRef.current) {
      if (Math.abs(dy) > 10 && Math.abs(dy) > Math.abs(dx)) {
        resetGesture();
        return;
      }
      if (dx > 10) {
        lockedHorizontalRef.current = true;
        setDragging(true);
      } else {
        return;
      }
    }
    setDragX(Math.max(0, dx));
  };

  const handleTouchEnd = () => {
    if (!trackingRef.current || !lockedHorizontalRef.current) {
      resetGesture();
      return;
    }
    const elapsed = Math.max(1, performance.now() - startTimeRef.current);
    const velocity = dragX / elapsed;
    const width = containerRef.current?.clientWidth || window.innerWidth || 390;
    const shouldDismiss =
      dragX >= Math.min(COMMIT_DISTANCE_PX, width * 0.28) ||
      velocity >= COMMIT_VELOCITY_PX_PER_MS;
    resetGesture();
    if (shouldDismiss) {
      onBack();
    }
  };

  return (
    <div
      ref={containerRef}
      inert={hidden}
      aria-hidden={hidden || undefined}
      onTouchStart={handleTouchStart}
      onTouchMove={handleTouchMove}
      onTouchEnd={handleTouchEnd}
      onTouchCancel={resetGesture}
      className={`animate-ios-detail ${className}`}
      style={{
        transform: dragX > 0 ? `translate3d(${dragX}px, 0, 0)` : undefined,
        transition: dragging || window.matchMedia?.("(prefers-reduced-motion: reduce)").matches ? "none" : "transform 180ms cubic-bezier(0.32, 0.72, 0, 1)",
        boxShadow: dragX > 0 ? "-12px 0 32px rgba(0, 0, 0, 0.55)" : undefined,
      }}
    >
      {children}
    </div>
  );
}
