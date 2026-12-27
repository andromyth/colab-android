const test = require("node:test");
const assert = require("node:assert/strict");
const vm = require("node:vm");
const fs = require("node:fs");
const script = fs.readFileSync("app/src/main/assets/notebook-controls/controls.js", "utf8");
function element(text, {button = false, scroll = false, bottom = false} = {}) {
  return {
    id: scroll ? "notebook" : "", className: "", textContent: text,
    scrollTop: bottom ? 600 : 0, scrollHeight: scroll ? 1000 : 100, clientHeight: scroll ? 400 : 100,
    getAttribute: () => null, matches: selector => button && selector.startsWith("button,"),
    getBoundingClientRect: () => ({width: 300, height: 400, top: 0, bottom: 400, left: 0, right: 300}),
    click() { this.clicked = true; },
    scrollBy({top}) { this.scrollTop += top; },
    overflowY: scroll ? "auto" : "visible",
  };
}
function setup(items, {width = 360, height = 640, path = "/drive/test"} = {}) {
  let listener, result;
  const port = { onMessage: {addListener(fn) { listener = fn; }}, postMessage(msg) { result = msg; } };
  const listeners = {};
  const screen = {width, height, availWidth: width};
  const meta = {content: "width=device-width", getAttribute(){return this.content;}, setAttribute(_,v){this.content=v;}};
  vm.runInNewContext(script, { browser: {runtime: {connectNative: () => port}},
    document: {querySelectorAll: () => items, scrollingElement: null, head: {}, querySelector: () => meta},
    screen, location: {pathname: path}, window: {addEventListener(name, fn){listeners[name]=fn;}},
    innerWidth: 360, innerHeight: 640,
    getComputedStyle: e => ({display: "block", visibility: "visible", overflowY: e.overflowY, overflowX: e.overflowX}),
  });
  const act = action => { listener({action}); return result.handled; };
  Object.assign(act,{screen, meta, listeners});
  return act;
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

test("portrait fits toolbar; normal mode restores original viewport", () => {
  const action = setup([]);
  assert.match(action.meta.content, /width=1180/);
  assert.equal(action("normal"), true);
  assert.equal(action.meta.content, "width=device-width");
  assert.equal(action("fit"), true);
  assert.match(action.meta.content, /width=1180/);
});
test("auto fit restores viewport on landscape rotation", () => {
  const action = setup([]);
  Object.assign(action.screen, {width:640,height:360,availWidth:640});
  action.listeners.resize();
  assert.equal(action.meta.content, "width=device-width");
});
test("portrait can invoke rendered toolbar controls outside viewport", () => {
  const connect = element("Connect", {button:true});
  connect.getBoundingClientRect = () => ({width: 100,height: 30,left: 700,right: 800,top: 0,bottom: 30});
  const action = setup([connect]);
  assert.equal(action("connect"), true);
  assert.equal(connect.clicked,true);
});
test("home page remains unmodified", () => {
  const action = setup([], {path: "/"});
  assert.equal(action("fit"), false);
  assert.equal(action.meta.content,"width=device-width");
});

test("a loading screen cannot report an editor or execute anything", () => {
  const loading = element("Loading…");
  const close = element("Close", {button:true});
  const items = [loading, close];
  const action = setup(items);
  assert.equal(action("editorReady"), false);
  const run = element("Run all", {button:true});
  items.push(run);
  assert.equal(action("editorReady"), true);
  assert.equal(run.clicked, undefined);
  assert.equal(close.clicked, undefined);
});
test("an editor cell is recognized without English toolbar labels", () => {
  const cell = element("");
  cell.matches = selector => selector.includes("colab-code-cell");
  assert.equal(setup([cell])("editorReady"), true);
});
