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
  /** "remote": the server is on another machine; "on_phone": it is the phone. */
  mode: 'remote' | 'on_phone';
  /** Opens the app's own settings screen (which server, the server on the phone). */
  openSettings(): Promise<unknown>;
  /**
   * Tells the app this page shows its own way into those settings, so the app
   * draws no button of its own over the page (it does over a page that never
   * says so — an older server's). Absent in apps older than the handshake.
   */
  settingsShown?(): Promise<unknown>;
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
