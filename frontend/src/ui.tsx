import { useEffect, useRef, type ReactNode } from "react";
import { ChevronLeft, ChevronRight, LoaderCircle, X } from "lucide-react";
import type { Page } from "./api";

export function Brand() {
  return (
    <div className="brand">
      <svg viewBox="0 0 36 36" width="34" aria-hidden="true">
        <path
          fill="currentColor"
          d="M2 25 12 8h7L9 25zm10 3L24 8h10L22 28zm14 0 5-9 5 9z"
        />
      </svg>
      RateLimit<span>X</span>
    </div>
  );
}
export function Title({
  title,
  subtitle,
  children,
}: {
  title: string;
  subtitle: string;
  children?: ReactNode;
}) {
  return (
    <header className="pageHead">
      <div>
        <h1>{title}</h1>
        <p>{subtitle}</p>
      </div>
      {children}
    </header>
  );
}
export function State({
  error,
  refresh,
}: {
  error?: string;
  refresh?: () => void;
}) {
  return (
    <div className="empty" role="status">
      {error ? (
        <>
          {error}{" "}
          {refresh && (
            <button className="soft" onClick={refresh}>
              Retry
            </button>
          )}
        </>
      ) : (
        <>
          <LoaderCircle className="animate-spin" />
          Loading…
        </>
      )}
    </div>
  );
}
export function Notice({
  error,
  success,
}: {
  error?: string;
  success?: string;
}) {
  return error ? (
    <p role="alert" className="bad">
      {error}
    </p>
  ) : success ? (
    <p className="good" role="status">
      {success}
    </p>
  ) : null;
}
export function Pager({
  data,
  go,
}: {
  data: Page;
  go: (page: number) => void;
}) {
  return (
    <footer className="pager">
      <span>{data.totalElements} total</span>
      <div className="row">
        <button
          className="soft"
          aria-label="Previous page"
          disabled={!data.page}
          onClick={() => go(data.page - 1)}
        >
          <ChevronLeft />
        </button>
        Page {data.page + 1}
        <button
          className="soft"
          aria-label="Next page"
          disabled={(data.page + 1) * data.size >= data.totalElements}
          onClick={() => go(data.page + 1)}
        >
          <ChevronRight />
        </button>
      </div>
    </footer>
  );
}
export function Modal({
  title,
  close,
  children,
}: {
  title: string;
  close: () => void;
  children: ReactNode;
}) {
  const ref = useRef<HTMLDialogElement>(null);
  useEffect(() => {
    const dialog = ref.current!;
    dialog.showModal();
    return () => dialog.close();
  }, []);
  return (
    <dialog
      aria-label={title}
      ref={ref}
      onCancel={(e) => {
        e.preventDefault();
        close();
      }}
    >
      <div className="between mb-5">
        <h2>{title}</h2>
        <button className="icon" aria-label="Close" onClick={close}>
          <X />
        </button>
      </div>
      {children}
    </dialog>
  );
}
