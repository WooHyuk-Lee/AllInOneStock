import { useSyncExternalStore } from "react";
import { getToken } from "../api/auth";
const subscribe = (listener: () => void) => {
  window.addEventListener("auth-change", listener);
  return () => window.removeEventListener("auth-change", listener);
};
export const useSession = () =>
  useSyncExternalStore(subscribe, getToken, () => null);
