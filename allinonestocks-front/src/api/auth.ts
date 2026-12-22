// Authentication is intentionally memory-only. Reload requires login; order intents survive.
let token: string | null = null;
export const getToken = () => token;
export const setToken = (value: string) => { token = value; localStorage.removeItem('token'); window.dispatchEvent(new Event('auth-change')); };
export const clearToken = () => { token = null; localStorage.removeItem('token'); window.dispatchEvent(new Event('auth-change')); };
