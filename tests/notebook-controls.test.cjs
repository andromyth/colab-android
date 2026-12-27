const test = require("node:test");
const assert = require("node:assert/strict");
const vm = require("node:vm");
const fs = require("node:fs");
const script = fs.readFileSync("app/src/main/assets/notebook-controls/controls.js", "utf8");
function element(text, {button = false, scroll = false, bottom = false} = {}) {
  return {
    id: scroll ? "notebook" : "", className: "", textContent: text,
    scrollTop: bottom ? 600 : 0, scrollHeight: scroll ? 1000 : 100, clientHeight: scroll ? 400 : 100,
    getAttribute: () => null, matches: () => button,
    getBoundingClientRect: () => ({width: 300, height: 400, top: 0, bottom: 400, left: 0, right: 300}),
    click() { this.clicked = true; },
    scrollBy({top}) { this.scrollTop += top; },
    overflowY: scroll ? "auto" : "visible",
  };
}
function setup(items) {
  let listener, result;
  const port = { onMessage: {addListener(fn) { listener = fn; }}, postMessage(msg) { result = msg; } };
  vm.runInNewContext(script, { browser: {runtime: {connectNative: () => port}},
    document: {querySelectorAll: () => items, scrollingElement: null},
    innerWidth: 360, innerHeight: 640,
    getComputedStyle: e => ({display: "block", visibility: "visible", overflowY: e.overflowY}),
  });
  return action => { listener({action}); return result.handled; };
}
test("Editor and Run all are explicit actions", () => {
  const notebook = element("Notebook", {button:true}), run = element("Run all", {button:true});
  const action = setup([notebook,run]);
  assert.equal(action("notebook"), true);
  assert.equal(notebook.clicked, true);
  assert.equal(run.clicked, undefined);
  assert.equal(action("runAll"), true);
  assert.equal(run.clicked, true);
});
test("scroll moves a scrollable notebook, with boundary fallback", () => {
  const target = element("", {scroll:true});
  const action = setup([target]);
  assert.equal(action("up"), false);
  assert.equal(action("down"), true);
  assert.equal(target.scrollTop, 300);
  assert.equal(action("up"), true);
  assert.equal(target.scrollTop, 0);
});
test("missing and disabled controls are not clicked", () => {
  const blocked = element("Run all",{button:true}); blocked.disabled = true;
  const action = setup([blocked]);
  assert.equal(action("runAll"), false);
  assert.equal(blocked.clicked, undefined);
  assert.equal(action("notebook"), false);
});
