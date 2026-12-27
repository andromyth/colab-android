// Only explicit native toolbar actions. No timers, keepalives, credentials,
// notebook source, outputs, or network requests.
(() => {
  const port = browser.runtime.connectNative("notebookControls");
  function elements(root = document) {
    const all = [...root.querySelectorAll("*")];
    for (const e of [...all]) if (e.shadowRoot) all.push(...elements(e.shadowRoot));
    return all;
  }
  function visible(e) {
    const r = e.getBoundingClientRect(), s = getComputedStyle(e);
    return r.width > 0 && r.height > 0 && r.bottom > 0 && r.right > 0 &&
      r.top < innerHeight && r.left < innerWidth &&
      s.visibility !== "hidden" && s.display !== "none";
  }
  function label(e) {
    return (e.getAttribute("aria-label") || e.getAttribute("title") ||
      e.textContent || "").trim().replace(/\s+/g, " ").toLowerCase();
  }
  function control(items, labels) {
    return items.find(e => e.matches('button,[role="button"],[role="tab"],[role="menuitem"],paper-icon-button,colab-toolbar-button') &&
      visible(e) && !e.disabled && e.getAttribute("aria-disabled") !== "true" && labels.includes(label(e)));
  }
  function scroll(items, direction) {
    const sign = direction === "down" ? 1 : -1;
    // Prefer a notebook/cell scroller; otherwise choose the largest visible
    // vertical scroller that can move in this direction.
    const candidates = items.filter(e => visible(e) &&
      /auto|scroll/.test(getComputedStyle(e).overflowY) &&
      e.scrollHeight > e.clientHeight + 2 &&
      (sign > 0 ? e.scrollTop + e.clientHeight < e.scrollHeight - 2 : e.scrollTop > 2));
    candidates.sort((a, b) => {
      const score = e => {
        const r = e.getBoundingClientRect();
        const name = String(e.id) + " " + String(e.className);
        return Math.min(r.width, innerWidth) * Math.min(r.height, innerHeight) *
          (/notebook|cell-list|cell-container/i.test(name) ? 3 : 1);
      };
      return score(b) - score(a);
    });
    const target = candidates[0] || document.scrollingElement;
    if (!target || !(sign > 0 ? target.scrollTop + target.clientHeight < target.scrollHeight - 2 : target.scrollTop > 2)) return false;
    target.scrollBy({top: sign * Math.max(150, target.clientHeight * .75), behavior: "auto"});
    return true;
  }
  port.onMessage.addListener(message => {
    if (!message || typeof message.action !== "string") return;
    let handled = false;
    try {
      const items = elements();
      if (message.action === "notebook") {
        const el = control(items, ["notebook"]);
        if (el) { el.click(); handled = true; }
      } else if (message.action === "runAll") {
        const el = control(items, ["run all", "run all cells"]);
        if (el) { el.click(); handled = true; }
      } else if (message.action === "up" || message.action === "down") {
        handled = scroll(items, message.action);
      }
    } catch (_) { /* a site update must fail safely */ }
    port.postMessage({action: message.action, handled});
  });
})();
