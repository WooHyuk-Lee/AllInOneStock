import { useSyncExternalStore } from "react";
import { pending } from "../api/orders";
const subscribe = (listener: () => void) => {
  window.addEventListener("order-intent", listener);
  window.addEventListener("storage", listener);
  return () => {
    window.removeEventListener("order-intent", listener);
    window.removeEventListener("storage", listener);
  };
};
export function usePendingOrder(scope?: string) {
  return useSyncExternalStore(
    subscribe,
    () => {
      if (!scope) return false;
      try {
        return !!pending(scope);
      } catch {
        return true;
      }
    },
    () => false,
  );
}
