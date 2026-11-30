/**
 * The Thought Mesh Android app, when the page is running inside it.
 *
 * The app shows this very page in a web view and adds `window.thoughtmeshApp`
 * before the page's own scripts run, on the server's origin only
 * (apps/android/app/src/main/assets/thoughtmesh-bridge.js). In a browser it is
 * absent, and everything that depends on it is simply not shown: nothing the
 * page does changes outside the app.
 */
export interface ThoughtMeshApp {
  platform: 'android';
  /** "remote": the server is on another machine. ("on_phone" came from app
   *  builds that ran the server on the phone; the phone mode is native now.) */
  mode: 'remote' | 'on_phone';
  /** Opens the app's own settings screen (which server, or the phone's own notes). */
  openSettings(): Promise<unknown>;
}

declare global {
  interface Window {
    thoughtmeshApp?: ThoughtMeshApp;
  }
}

/** The app around this page, or null in a browser. */
export function nativeApp(): ThoughtMeshApp | null {
  const app = typeof window === 'undefined' ? undefined : window.thoughtmeshApp;
  return app && typeof app.openSettings === 'function' ? app : null;
}
