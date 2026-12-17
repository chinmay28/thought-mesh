import { useEffect } from 'react';
import { nativeApp } from '../lib/nativeApp.ts';

/**
 * A ⚙ in the header that opens the Android app's own settings — which server
 * it shows, the switch between it and the phone, and how the one on the phone
 * runs. Rendered only inside the app; a browser has no such settings and sees
 * nothing here.
 *
 * On mounting it tells the app it is there (`settingsShown`), so the app does
 * not draw its own settings button over the page; an app too old to ask is
 * left alone.
 */
export function AppSettingsButton() {
  const app = nativeApp();
  useEffect(() => {
    app?.settingsShown?.().catch(() => {});
  }, [app]);
  if (!app) return null;
  return (
    <button
      type="button"
      className="btn btn--ghost app__app-settings"
      title="App settings"
      aria-label="App settings"
      onClick={() => {
        app.openSettings().catch(() => {});
      }}
    >
      <svg viewBox="0 0 24 24" width="20" height="20" aria-hidden="true" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round">
        <circle cx="12" cy="12" r="3" />
        <path d="M19.4 15a1.7 1.7 0 0 0 .3 1.8l.1.1a2 2 0 1 1-2.8 2.8l-.1-.1a1.7 1.7 0 0 0-1.8-.3 1.7 1.7 0 0 0-1 1.5V21a2 2 0 1 1-4 0v-.1a1.7 1.7 0 0 0-1.1-1.5 1.7 1.7 0 0 0-1.8.3l-.1.1a2 2 0 1 1-2.8-2.8l.1-.1a1.7 1.7 0 0 0 .3-1.8 1.7 1.7 0 0 0-1.5-1H3a2 2 0 1 1 0-4h.1a1.7 1.7 0 0 0 1.5-1.1 1.7 1.7 0 0 0-.3-1.8l-.1-.1a2 2 0 1 1 2.8-2.8l.1.1a1.7 1.7 0 0 0 1.8.3H9a1.7 1.7 0 0 0 1-1.5V3a2 2 0 1 1 4 0v.1a1.7 1.7 0 0 0 1 1.5 1.7 1.7 0 0 0 1.8-.3l.1-.1a2 2 0 1 1 2.8 2.8l-.1.1a1.7 1.7 0 0 0-.3 1.8V9a1.7 1.7 0 0 0 1.5 1H21a2 2 0 1 1 0 4h-.1a1.7 1.7 0 0 0-1.5 1z" />
      </svg>
    </button>
  );
}
