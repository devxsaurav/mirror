import { useEffect, useRef, type ReactNode } from "react";

/** Native modal: focus stays inside, Escape closes, the page behind is inert. */
export function Dialog({
  label,
  onClose,
  children,
}: {
  label: string;
  onClose: () => void;
  children: ReactNode;
}) {
  const ref = useRef<HTMLDialogElement>(null);
  useEffect(() => {
    const dialog = ref.current;
    const opener = document.activeElement as HTMLElement | null;
    if (dialog && !dialog.open) dialog.showModal();
    return () => {
      dialog?.close();
      opener?.focus?.();
    };
  }, []);
  return (
    <dialog
      ref={ref}
      aria-label={label}
      onCancel={(e) => {
        e.preventDefault();
        onClose();
      }}
      // App-wide shortcuts must not act on the screen behind.
      onKeyDown={(e) => e.stopPropagation()}
      className="profile-dialog surface-popover m-auto w-[min(560px,calc(100vw-32px))] max-h-[calc(100vh-48px)] overflow-y-auto rounded-2xl border border-[var(--hairline-strong)] bg-[var(--surface-2)] p-6 text-[var(--ink-primary)] shadow-2xl"
    >
      {children}
    </dialog>
  );
}
