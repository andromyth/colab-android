// Colab-only layout adaptation and explicit toolbar actions. No credentials,
// code/output extraction, background interactions, or network requests.
(() => {
  const isNotebook = () => /^\/(drive|github|notebooks|gist)\//.test(location.pathname);
  let originalViewport = null, createdViewport = false, fitMode = "auto", applied = null;
  function updateFit(force = false) {
    if (!isNotebook() || !document.head) return false;
    const width = screen.availWidth || screen.width;
    const portrait = screen.width < screen.height;
    const fit = fitMode === "fit" || (fitMode === "auto" && portrait && width < 700);
    const key = fit ? "fit:" + width : "normal";
    if (applied === key && force !== true) return true;
    let meta = document.querySelector('meta[name="viewport"]');
    if (fit) {
      if (applied === null || applied === "normal") {
        originalViewport = meta ? meta.getAttribute("content") : null;
        createdViewport = !meta;
      }
      if (!meta) {
        meta = document.createElement("meta");
        meta.name = "viewport";
        document.head.appendChild(meta);
      }
      const scale = Math.min(1, Math.max(0.2, width / 1180));
      meta.setAttribute("content", "width=1180, initial-scale=" + scale.toFixed(3) + ", user-scalable=yes");
    } else if (applied && applied !== "normal" && meta) {
      if (createdViewport) meta.remove();
      else if (originalViewport === null) meta.removeAttribute("content");
      else meta.setAttribute("content", originalViewport);
    }
    applied = key;
    return true;
  }
  // The width key prevents viewport-generated resize events reapplying the
  // transform. On rotation the original site viewport is restored.
  updateFit();
  window.addEventListener("resize", updateFit);
  window.addEventListener("orientationchange", updateFit);

  let port;
  try { port = browser.runtime.connectNative("notebookControls"); }
  catch (_) { return; }

  function elements(root = document) {
    const all = [...root.querySelectorAll("*")];
    for (const e of [...all]) if (e.shadowRoot) all.push(...elements(e.shadowRoot));
    if (root.shadowRoot) all.push(...elements(root.shadowRoot));
    return all;
  }
  function rendered(e) {
    const r = e.getBoundingClientRect(), s = getComputedStyle(e);
    return r.width > 0 && r.height > 0 && s.visibility !== "hidden" && s.display !== "none" &&
      e.getAttribute("aria-hidden") !== "true";
  }
  function visible(e) {
    const r = e.getBoundingClientRect();
    return rendered(e) && r.bottom > 0 && r.right > 0 && r.top < innerHeight && r.left < innerWidth;
  }
  function labels(e) {
    return [e.getAttribute("aria-label"), e.getAttribute("title"), e.textContent]
      .filter(Boolean).map(v => v.trim().replace(/\s+/g, " ").toLowerCase()
        .replace(/\s*\((ctrl|shift|alt|cmd|⌘)[^)]*\)$/, ""));
  }
  function control(items, wanted) {
    return items.find(e => e.matches('button,[role="button"],[role="tab"],[role="menuitem"],paper-icon-button,colab-toolbar-button,colab-menu-button,colab-run-button') &&
      rendered(e) && !e.disabled && e.getAttribute("aria-disabled") !== "true" &&
      labels(e).some(label => wanted.includes(label)));
  }
  function scroll(items, direction) {
    const horizontal = direction === "left" || direction === "right";
    const sign = direction === "down" || direction === "right" ? 1 : -1;
    const extent = horizontal ? "scrollWidth" : "scrollHeight";
    const size = horizontal ? "clientWidth" : "clientHeight";
    const pos = horizontal ? "scrollLeft" : "scrollTop";
    const canMove = e => e && e[extent] > e[size] + 2 &&
      (sign > 0 ? e[pos] + e[size] < e[extent] - 2 : e[pos] > 2);
    const candidates = items.filter(e => visible(e) &&
      /auto|scroll/.test(horizontal ? getComputedStyle(e).overflowX : getComputedStyle(e).overflowY) &&
      canMove(e));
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
    if (!canMove(target)) return false;
    const delta = sign * Math.max(150, target[size] * .75);
    target.scrollBy(horizontal ? {left: delta, behavior: "auto"} : {top: delta, behavior: "auto"});
    return true;
  }
  const commands = {
    notebook: ["notebook"],
    runAll: ["run all", "run all cells"],
    connect: ["connect", "connect to runtime", "connect to a hosted runtime"],
    copyDrive: ["copy to drive", "save a copy in drive"],
    runtimeMenu: ["runtime"],
    fileMenu: ["file"],
    addCode: ["+ code", "code", "add code cell"],
    interrupt: ["interrupt execution", "stop execution", "interrupt"],
  };
  function selectedRun(items) {
    // Only act on an explicitly selected code cell. Never run the first code
    // cell by mistake if the page does not expose a current selection.
    const cell = items.find(e => e.matches('colab-code-cell.selected,colab-code-cell.focused,colab-code-cell[aria-selected="true"],colab-code-cell[focused],colab-code-cell[selected]') && rendered(e));
    if (!cell) return false;
    const run = control(elements(cell), ["run cell", "execute cell"]);
    if (!run) return false;
    run.click();
    return true;
  }
  port.onMessage.addListener(message => {
    if (!message || typeof message.action !== "string") return;
    let handled = false;
    try {
      const action = message.action;
      if (action === "editorReady") {
        // Report only the presence of rendered editor UI, never cell contents.
        const items = elements();
        handled = items.some(e => e.matches("colab-code-cell,colab-text-cell,colab-run-button,.cell.code,.cell.text") && rendered(e)) ||
          !!control(items, commands.runAll);
      } else if (action === "fit" || action === "normal") {
        fitMode = action;
        handled = updateFit(true);
      } else {
        const items = elements();
        if (action === "run") handled = selectedRun(items);
        else if (Object.prototype.hasOwnProperty.call(commands, action)) {
          const el = control(items, commands[action]);
          if (el) { el.click(); handled = true; }
        } else if (["up", "down", "left", "right"].includes(action)) handled = scroll(items, action);
      }
    } catch (_) { /* a site update must fail safely */ }
    port.postMessage({action: message.action, handled});
  });
})();
