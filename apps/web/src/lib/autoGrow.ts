/** The part of a window `fitToContent` needs — narrow so tests can fake it. */
export interface Scroller {
  readonly scrollX: number;
  readonly scrollY: number;
  scrollTo(x: number, y: number): void;
}

/**
 * Resize a textarea to exactly fit its content, leaving the page where it is.
 *
 * Measuring needs the height dropped to `auto` first, or a textarea that
 * should shrink never would. For that instant the page is shorter, and a
 * browser scrolled past the new end clamps its scroll position — then keeps
 * it clamped once the height is back. The writer is thrown to the top of the
 * note (or, on some engines, the bottom). Typing hides it, because a keystroke
 * scrolls the caret back into view; a change made from code — a toolbar
 * button, a picked suggestion — has no such rescue. So the scroll position is
 * put back by hand, and only if it actually moved.
 */
export function fitToContent(el: HTMLTextAreaElement, scroller: Scroller = window): void {
  const { scrollX, scrollY } = scroller;
  el.style.height = 'auto';
  el.style.height = `${el.scrollHeight + 2}px`;
  if (scroller.scrollX !== scrollX || scroller.scrollY !== scrollY) {
    scroller.scrollTo(scrollX, scrollY);
  }
}
