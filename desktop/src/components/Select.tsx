import { useEffect, useId, useRef, useState } from "react";
import { Check, ChevronDown } from "lucide-react";

export interface SelectOption {
  value: string;
  label: string;
  hint?: string;
}

interface SelectProps {
  value: string;
  options: SelectOption[];
  onChange: (value: string) => void;
  placeholder?: string;
  ariaLabel?: string;
  minWidth?: number;
  align?: "left" | "right";
  className?: string;
}

export function Select({
  value,
  options,
  onChange,
  placeholder = "Select...",
  ariaLabel,
  minWidth = 156,
  align = "right",
  className = "",
}: SelectProps) {
  const [open, setOpen] = useState(false);
  const [openUp, setOpenUp] = useState(false);
  const [activeIdx, setActiveIdx] = useState(-1);

  const rootRef = useRef<HTMLDivElement | null>(null);
  const triggerRef = useRef<HTMLButtonElement | null>(null);
  const listRef = useRef<HTMLDivElement | null>(null);
  const listboxId = useId();

  const selectedIdx = options.findIndex((o) => o.value === value);
  const selected = selectedIdx >= 0 ? options[selectedIdx] : null;

  const openMenu = () => {
    if (triggerRef.current) {
      const rect = triggerRef.current.getBoundingClientRect();
      const estimatedHeight = Math.min(264, options.length * 36 + 16);
      const spaceBelow = window.innerHeight - rect.bottom - 12;
      const spaceAbove = rect.top - 12;
      setOpenUp(spaceBelow < estimatedHeight && spaceAbove > spaceBelow);
    }
    setActiveIdx(selectedIdx >= 0 ? selectedIdx : 0);
    setOpen(true);
  };

  const closeMenu = (restoreFocus = false) => {
    setOpen(false);
    if (restoreFocus) {
      triggerRef.current?.focus();
    }
  };

  useEffect(() => {
    if (!open) return;

    const onPointerDown = (e: PointerEvent) => {
      if (rootRef.current && !rootRef.current.contains(e.target as Node)) {
        setOpen(false);
      }
    };
    const onResize = () => setOpen(false);

    window.addEventListener("pointerdown", onPointerDown, true);
    window.addEventListener("resize", onResize);
    return () => {
      window.removeEventListener("pointerdown", onPointerDown, true);
      window.removeEventListener("resize", onResize);
    };
  }, [open]);

  // Scroll highlighted option into view cleanly
  useEffect(() => {
    if (!open || activeIdx < 0 || !listRef.current) return;
    const item = listRef.current.children[activeIdx] as HTMLElement | undefined;
    item?.scrollIntoView({ block: "nearest" });
  }, [open, activeIdx]);

  const handleKeyDown = (e: React.KeyboardEvent) => {
    if (!open) {
      if (e.key === "ArrowDown" || e.key === "ArrowUp" || e.key === "Enter" || e.key === " ") {
        e.preventDefault();
        openMenu();
      }
      return;
    }

    switch (e.key) {
      case "Escape":
        e.preventDefault();
        closeMenu(true);
        break;
      case "Tab":
        closeMenu(false);
        break;
      case "ArrowDown":
        e.preventDefault();
        setActiveIdx((i) => (i + 1) % Math.max(1, options.length));
        break;
      case "ArrowUp":
        e.preventDefault();
        setActiveIdx((i) => (i - 1 + options.length) % Math.max(1, options.length));
        break;
      case "Home":
        e.preventDefault();
        setActiveIdx(0);
        break;
      case "End":
        e.preventDefault();
        setActiveIdx(options.length - 1);
        break;
      case "Enter":
      case " ":
        e.preventDefault();
        if (options[activeIdx]) {
          onChange(options[activeIdx].value);
        }
        closeMenu(true);
        break;
    }
  };

  return (
    <div
      ref={rootRef}
      onKeyDown={handleKeyDown}
      className={`relative inline-block ${className}`}
      style={{ minWidth }}
    >
      <button
        ref={triggerRef}
        type="button"
        role="combobox"
        aria-label={ariaLabel}
        aria-expanded={open}
        aria-haspopup="listbox"
        aria-controls={listboxId}
        onClick={() => (open ? closeMenu(false) : openMenu())}
        className={`btn-press w-full h-8.5 px-3 rounded-lg bg-[#08080c] border text-[12.5px] font-medium flex items-center justify-between gap-2.5 cursor-pointer outline-none transition-colors ${
          open
            ? "border-white/[0.24] bg-[#0e0e14] text-[#f4f4f6]"
            : "border-white/[0.09] hover:border-white/[0.17] hover:bg-[#0d0d12] text-[#e8e8f0]"
        }`}
      >
        <span className="truncate">{selected ? selected.label : placeholder}</span>
        <ChevronDown
          className={`h-3.5 w-3.5 text-[#787886] shrink-0 transition-transform duration-160 ease-out ${
            open ? "rotate-180 text-[#d4d4dc]" : ""
          }`}
        />
      </button>

      {open && (
        <div
          id={listboxId}
          ref={listRef}
          role="listbox"
          className={`animate-popover absolute z-50 w-full min-w-[176px] max-h-[260px] overflow-y-auto rounded-xl surface-popover p-1 space-y-0.5 ${
            align === "right" ? "right-0" : "left-0"
          } ${
            openUp
              ? "bottom-full mb-1.5 origin-bottom"
              : "top-full mt-1.5 origin-top"
          }`}
        >
          {options.map((opt, idx) => {
            const isSelected = opt.value === value;
            const isActive = idx === activeIdx;
            return (
              <button
                key={opt.value}
                type="button"
                role="option"
                aria-selected={isSelected}
                onMouseEnter={() => setActiveIdx(idx)}
                onClick={() => {
                  onChange(opt.value);
                  closeMenu(true);
                }}
                className={`w-full px-2.5 py-1.5 rounded-lg text-left text-[12.5px] flex items-center justify-between gap-2 cursor-pointer transition-colors ${
                  isSelected
                    ? "bg-white/[0.1] text-[#f4f4f6] font-medium"
                    : isActive
                      ? "bg-white/[0.06] text-[#f4f4f6]"
                      : "text-[#b8b8c6] hover:bg-white/[0.05] hover:text-[#f4f4f6]"
                }`}
              >
                <span className="truncate flex items-center gap-2 min-w-0">
                  <span className="truncate">{opt.label}</span>
                  {opt.hint && (
                    <span className="font-mono-num text-[11px] text-[#6d6d7b] shrink-0">
                      {opt.hint}
                    </span>
                  )}
                </span>
                {isSelected && (
                  <Check className="h-3.5 w-3.5 text-[#f4f4f6] shrink-0" />
                )}
              </button>
            );
          })}
        </div>
      )}
    </div>
  );
}
