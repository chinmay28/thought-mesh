import { afterEach, describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { AppSettingsButton } from './AppSettingsButton.tsx';
import { nativeApp } from '../lib/nativeApp.ts';

afterEach(() => {
  delete window.thoughtmeshApp;
});

describe('nativeApp', () => {
  it('is null in a browser', () => {
    expect(nativeApp()).toBeNull();
  });

  it('is null for something that only looks like the app', () => {
    (window as unknown as { thoughtmeshApp: unknown }).thoughtmeshApp = { platform: 'android' };
    expect(nativeApp()).toBeNull();
  });
});

describe('AppSettingsButton', () => {
  it('renders nothing in a browser', () => {
    const { container } = render(<AppSettingsButton />);
    expect(container).toBeEmptyDOMElement();
  });

  it('tells the app it is showing, once, inside the Android app', () => {
    const settingsShown = vi.fn(() => Promise.resolve({}));
    window.thoughtmeshApp = {
      platform: 'android',
      mode: 'remote',
      openSettings: vi.fn(() => Promise.resolve({})),
      settingsShown,
    };
    const { rerender } = render(<AppSettingsButton />);
    rerender(<AppSettingsButton />);
    expect(screen.getByRole('button', { name: 'App settings' })).toBeInTheDocument();
    expect(settingsShown).toHaveBeenCalledTimes(1);
  });

  it('still works in an app too old to be told', () => {
    window.thoughtmeshApp = { platform: 'android', mode: 'remote', openSettings: vi.fn(() => Promise.resolve({})) };
    render(<AppSettingsButton />);
    expect(screen.getByRole('button', { name: 'App settings' })).toBeInTheDocument();
  });

  it('opens the app settings inside the Android app', async () => {
    const openSettings = vi.fn(() => Promise.resolve({}));
    window.thoughtmeshApp = { platform: 'android', mode: 'on_phone', openSettings };
    const user = userEvent.setup();
    render(<AppSettingsButton />);

    await user.click(screen.getByRole('button', { name: 'App settings' }));
    expect(openSettings).toHaveBeenCalledTimes(1);
  });
});
