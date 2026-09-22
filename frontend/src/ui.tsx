import { useEffect, useRef, type ReactNode } from "react";
import {
  Backpack,
  BookOpen,
  Coffee,
  Lamp,
  Laptop,
  Mouse,
  Package,
  PenTool,
} from "lucide-react";

export const orderStateLabels: Record<string, string> = {
  RECEIVED: "Recebido",
  RESERVING: "Reservando estoque",
  RESERVED: "Estoque reservado",
  PAYING: "Processando pagamento",
  ALLOCATING: "Confirmando alocação",
  CONFIRMED: "Confirmado",
  REJECTED: "Não concluído",
  CANCELLED: "Cancelado",
  CANCELLING: "Cancelamento em andamento",
  COMPENSATING: "Recuperação pendente",
  PAYMENT_UNKNOWN: "Aguardando confirmação do pagamento",
  RESERVE_UNKNOWN: "Aguardando confirmação da reserva",
  NEEDS_ATTENTION: "Intervenção necessária",
};
export function Badge({ state }: { state: string }) {
  return (
    <span
      className={`badge ${state === "CONFIRMED" ? "green" : ["REJECTED", "NEEDS_ATTENTION"].includes(state) ? "red" : ""}`}
    >
      <span />
      {orderStateLabels[state] || state}
    </span>
  );
}
export function ProductArt({
  name,
  index = 0,
}: {
  name: string;
  index?: number;
}) {
  const Icon = name.includes("Caderno")
    ? BookOpen
    : name.includes("Luminária")
      ? Lamp
      : name.includes("Caneca")
        ? Coffee
        : name.includes("Mochila")
          ? Backpack
          : name.includes("Mouse")
            ? Mouse
            : name.includes("canetas")
              ? PenTool
              : name.includes("notebook")
                ? Laptop
                : Package;
  return (
    <div className={`product-art tone-${index % 5}`} aria-hidden="true">
      <div className="art-circle" />
      <Icon strokeWidth={1.15} />
    </div>
  );
}
export function Field({
  label,
  children,
}: {
  label: string;
  children: ReactNode;
}) {
  return (
    <label className="field">
      <span>{label}</span>
      {children}
    </label>
  );
}
export function Modal({
  label,
  className = "",
  onDismiss,
  dismissOnBackdrop = false,
  children,
}: {
  label: string;
  className?: string;
  onDismiss: () => void;
  dismissOnBackdrop?: boolean;
  children: ReactNode;
}) {
  const dialog = useRef<HTMLDialogElement>(null);
  useEffect(() => {
    const element = dialog.current!;
    const opener = document.activeElement;
    element.showModal();
    return () => {
      element.close();
      if (opener instanceof HTMLElement && opener.isConnected) opener.focus();
    };
  }, []);

  return (
    <dialog
      ref={dialog}
      className={`modal ${className}`}
      aria-label={label}
      onClick={(event) => {
        if (!dismissOnBackdrop || event.target !== event.currentTarget) return;
        const { left, right, top, bottom } =
          event.currentTarget.getBoundingClientRect();
        if (
          event.clientX < left ||
          event.clientX > right ||
          event.clientY < top ||
          event.clientY > bottom
        )
          onDismiss();
      }}
      onCancel={(event) => {
        event.preventDefault();
        onDismiss();
      }}
    >
      {children}
    </dialog>
  );
}
