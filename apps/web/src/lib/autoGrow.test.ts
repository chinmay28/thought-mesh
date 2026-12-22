import { describe, expect, it } from 'vitest';
import { fitToContent, type Scroller } from './autoGrow.ts';

/**
 * A textarea whose content is `content` px tall (jsdom does no layout).
 * `onMeasure` runs when the height is read — the moment a real browser lays
 * the page out and clamps its scroll position.
 */
function textarea(content: number, onMeasure: () => void = () => {}): HTMLTextAreaElement {
  const el = document.createElement('textarea');
  Object.defineProperty(el, 'scrollHeight', {
    get: () => {
      onMeasure();
      return content;
    },
  });
  return el;
}

/**
 * A page that behaves like a browser: while the textarea is collapsed to
 * `auto` the document is short, and the scroll position is clamped to it.
 */
function page(el: HTMLTextAreaElement, y: number) {
  const calls: Array<[number, number]> = [];
  let scrollY = y;
  const scroller: Scroller = {
    scrollX: 0,
    get scrollY() {
      if (el.style.height === 'auto') scrollY = 0;
      return scrollY;
    },
    scrollTo(x, to) {
      calls.push([x, to]);
      scrollY = to;
    },
  };
  return { scroller, calls };
}

describe('fitToContent', () => {
  it('sizes the textarea to its content', () => {
    const el = textarea(400);
    fitToContent(el, page(el, 0).scroller);
    expect(el.style.height).toBe('402px');
  });

  it('puts the page back where it was when measuring moved it', () => {
    const el = textarea(9000, () => void scroller.scrollY);
    const { scroller, calls } = page(el, 3100);
    fitToContent(el, scroller);
    expect(calls).toEqual([[0, 3100]]);
    expect(scroller.scrollY).toBe(3100);
  });

  it('does not touch the scroll position when nothing moved', () => {
    const el = textarea(400);
    const { scroller, calls } = page(el, 0);
    fitToContent(el, scroller);
    expect(calls).toEqual([]);
  });
});
