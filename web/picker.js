// The picker: reads catalog.json (the same file built into inicia.exe), lets you tick apps, and
// offers inicia.exe under a name that carries the selection: inicia_7zip_vlc.exe. The exe reads
// its own name (Selection.fromFileName), so one file on a static host serves every selection.
// The name lists the ticked apps by id. Only when that's too long for a file name do whole
// categories go in as cat-<category>, suites as suite-<suite> and everything as "all"
// (Catalog.expand), and the page says those take in apps added to the catalog later.
"use strict";

const EXE = "inicia.exe";
// Windows allows 255 characters in a file name; leave room for a browser's " (1)" and the path
const MAX_NAME = 200;

const state = { apps: [], icons: {}, selected: new Set(), categories: new Map() };
const RELEASED = new Intl.DateTimeFormat(undefined, { year: "numeric", month: "short", day: "numeric", timeZone: "UTC" });
const { el } = inicia;

/** The same selector Catalog.categoryToken makes: "Developer tools" → cat-developer-tools. */
function categoryToken(category) {
  return "cat-" + category.toLowerCase().replace(/[^a-z0-9]+/g, "-").replace(/^-|-$/g, "");
}

/** The selection in catalog order, so the same picks always give the same file name. */
function selectedIds() {
  return state.apps.map((a) => a.id).filter((id) => state.selected.has(id));
}

/** The same selector Catalog.suiteToken makes: "Vitrina" → suite-vitrina. */
function suiteToken(suite) {
  return "suite-" + suite.toLowerCase().replace(/[^a-z0-9]+/g, "-").replace(/^-|-$/g, "");
}

/** Apps by suite, for suites with more than one app. */
function suites() {
  const bySuite = new Map();
  for (const app of state.apps) {
    if (!app.suite) continue;
    if (!bySuite.has(app.suite)) bySuite.set(app.suite, []);
    bySuite.get(app.suite).push(app);
  }
  return [...bySuite].filter(([, apps]) => apps.length > 1);
}

/**
 * The selection as the exe reads it: the ticked apps by id, so a saved file installs just what was
 * ticked. When that name is too long, whole suites as suite-…, whole categories as cat-… and
 * everything as "all", which the exe expands against the catalog it runs with (Catalog.expand).
 */
function selectionTokens() {
  const ids = selectedIds();
  if (fileName(ids).length <= MAX_NAME) return ids;
  if (ids.length === state.apps.length) return ["all"];
  const tokens = [];
  const covered = new Set();
  const whole = (apps) => apps.every((a) => state.selected.has(a.id));
  for (const [suite, apps] of suites()) {
    if (whole(apps)) {
      tokens.push(suiteToken(suite));
      apps.forEach((a) => covered.add(a.id));
    }
  }
  for (const [cat, apps] of state.categories) {
    const rest = apps.filter((a) => !covered.has(a.id));
    if (apps.length > 1 && rest.length > 1 && whole(apps)) {
      tokens.push(categoryToken(cat));
      apps.forEach((a) => covered.add(a.id));
    }
  }
  return tokens.concat(ids.filter((id) => !covered.has(id)));
}

function fileName(tokens) {
  return "inicia_" + tokens.join("_") + ".exe";
}

/** "Open source · GPL-3.0", "Proprietary" or "Subscription", from the catalog's SPDX id or word. */
function licenseBadge(license) {
  const kind = license === "Proprietary" ? "proprietary" : license === "Subscription" ? "subscription" : "open";
  const text = kind === "open" ? "Open source · " + license.replace(" WITH Classpath-exception-2.0", " + Classpath exception") : license;
  const title = kind === "open" ? "Open source, under the " + license + " license"
    : kind === "subscription" ? "Some use needs a paid subscription: see the app's note and website"
    : "Proprietary: free to use, not open source";
  return el("span", { class: "license license-" + kind, title }, text);
}

/** The size of the installer most PCs get: x64's, else the first one listed. */
function sizeOf(app) {
  const installer = app.installers.find((i) => i.arch === "x64") || app.installers[0];
  return installer && installer.size ? installer.size : null;
}

function formatSize(bytes) {
  const mb = bytes / (1024 * 1024);
  if (mb < 1) return Math.round(bytes / 1024) + " KB";
  if (mb < 10) return mb.toFixed(1) + " MB";
  if (mb < 1000) return Math.round(mb) + " MB";
  return (mb / 1024).toFixed(1) + " GB";
}

function nameOf(id) {
  const app = state.apps.find((a) => a.id === id);
  return app ? app.name : id;
}

/**
 * The ticked apps, then the ones they need that weren't ticked, as the exe adds them, each with
 * the ticked app that brings it in.
 */
function withRequirements(ids) {
  const out = ids.map((id) => ({ id, neededBy: null }));
  const seen = new Set(ids);
  for (let i = 0; i < out.length; i++) {
    const app = state.apps.find((a) => a.id === out[i].id);
    for (const r of (app && app.requires) || []) {
      if (!seen.has(r)) {
        seen.add(r);
        out.push({ id: r, neededBy: out[i].neededBy || out[i].id });
      }
    }
  }
  return out;
}

function select(apps, on) {
  for (const app of apps) {
    if (on) state.selected.add(app.id);
    else state.selected.delete(app.id);
    const input = document.getElementById("app-" + app.id);
    if (input) input.checked = on;
  }
  update();
}

function card(app) {
  const input = el("input", { type: "checkbox", name: "app", value: app.id, id: "app-" + app.id,
    "aria-describedby": "desc-" + app.id });
  input.checked = state.selected.has(app.id);
  input.addEventListener("change", () => select([app], input.checked));
  const meta = [app.version || "always the latest",
    app.released ? "released " + RELEASED.format(new Date(app.released + "T00:00:00Z")) : null,
    app.installers.map((i) => i.arch).join(" · ")].filter(Boolean).join(" · ");
  const extras = [];
  if (app.license) extras.push(licenseBadge(app.license));
  if (app.suite) extras.push(el("a", { class: "pill", href: "faq.html#suites" }, "Part of the " + app.suite + " Suite"));
  if (app.requires && app.requires.length) {
    extras.push(el("span", { class: "app-extra" }, "Also installs " + app.requires.map(nameOf).join(", ")));
  }
  if (app.note) extras.push(el("span", { class: "app-extra warn" }, app.note));

  const size = sizeOf(app);
  if (size) {
    const width = Math.max(4, Math.round(100 * (Math.log(size) - Math.log(state.minSize))
      / (Math.log(state.maxSize) - Math.log(state.minSize))));
    extras.unshift(el("span", { class: "app-size", title: "Download size, next to the other apps'" },
      el("span", { class: "size-bar", "aria-hidden": "true" }, el("span", { style: "width:" + width + "%" })),
      formatSize(size) + " download"));
  }

  const label = el("label", { class: "app", for: input.id },
    input,
    inicia.icon(app, state.icons),
    el("span", { class: "app-text" },
      el("span", { class: "app-title" }, el("span", { class: "app-name" }, app.name),
        el("span", { class: "app-version" }, app.version || "latest")),
      el("span", { class: "app-desc", id: "desc-" + app.id }, app.description || ""),
      el("span", { class: "app-meta" }, meta),
      ...extras));
  if (app.homepage) {
    const home = el("a", { class: "app-home", href: app.homepage, target: "_blank", rel: "noopener",
      title: app.name + "'s website", "aria-label": app.name + "'s website" }, "↗");
    // the link sits inside the card's label: following it mustn't tick the box
    home.addEventListener("click", (e) => e.stopPropagation());
    label.append(home);
  }
  // the compact view's tooltip: the card's text, for a row that shows only the name
  label.dataset.tip = [
    app.name + (app.version ? " " + app.version : ""),
    app.description,
    [app.version ? null : "always the latest",
      app.released ? "released " + RELEASED.format(new Date(app.released + "T00:00:00Z")) : null,
      app.installers.map((i) => i.arch).join(" · ")].filter(Boolean).join(" · "),
    [size ? formatSize(size) + " download" : null,
      app.license ? (/^(Proprietary|Subscription)$/.test(app.license) ? app.license : "Open source, " + app.license) : null,
      app.suite ? "part of the " + app.suite + " Suite" : null].filter(Boolean).join(" · "),
    app.requires && app.requires.length ? "Also installs " + app.requires.map(nameOf).join(", ") : null,
    app.note,
  ].filter(Boolean).join("\n");

  // the compact view's chevron: opens the row into the full card, without ticking the box
  const more = el("button", { type: "button", class: "app-more", "aria-expanded": "false",
    "aria-label": "Show " + app.name + "'s details" },
    svgChevron());
  more.addEventListener("click", (e) => {
    e.preventDefault();
    e.stopPropagation();
    const open = label.classList.toggle("open");
    more.setAttribute("aria-expanded", String(open));
    more.setAttribute("aria-label", (open ? "Hide " : "Show ") + app.name + "'s details");
  });
  label.append(more);
  return label;
}

function svgChevron() {
  const ns = "http://www.w3.org/2000/svg";
  const svg = document.createElementNS(ns, "svg");
  svg.setAttribute("viewBox", "0 0 16 16");
  svg.setAttribute("width", "14");
  svg.setAttribute("height", "14");
  svg.setAttribute("aria-hidden", "true");
  const path = document.createElementNS(ns, "path");
  path.setAttribute("d", "M4 6l4 4 4-4");
  path.setAttribute("fill", "none");
  path.setAttribute("stroke", "currentColor");
  path.setAttribute("stroke-width", "1.8");
  path.setAttribute("stroke-linecap", "round");
  path.setAttribute("stroke-linejoin", "round");
  svg.append(path);
  return svg;
}

function render() {
  const form = document.getElementById("apps");
  const sizes = state.apps.map(sizeOf).filter(Boolean);
  state.minSize = Math.min(...sizes);
  state.maxSize = Math.max(...sizes);
  for (const app of state.apps) {
    const cat = app.category || "Other";
    if (!state.categories.has(cat)) state.categories.set(cat, []);
    state.categories.get(cat).push(app);
  }
  for (const cat of [...state.categories.keys()].sort((a, b) => a.localeCompare(b))) {
    const apps = [...state.categories.get(cat)].sort((a, b) => a.name.localeCompare(b.name));
    const toggle = el("button", { type: "button", class: "link-button", "data-category": cat }, "Select all");
    toggle.addEventListener("click", () => select(apps, !apps.every((a) => state.selected.has(a.id))));
    form.append(el("fieldset", { class: "category" },
      el("legend", {}, el("span", {}, cat), toggle),
      el("div", { class: "grid" }, ...apps.map(card))));
  }
  form.hidden = false;
  document.getElementById("bulk").hidden = false;
}

function setLink(a, href, download) {
  if (href) {
    a.href = href;
    a.download = download;
    a.removeAttribute("aria-disabled");
  } else {
    a.removeAttribute("href");
    a.removeAttribute("download");
    a.setAttribute("aria-disabled", "true");
  }
}

let listUrl = null;

function update() {
  const ids = selectedIds();
  const n = ids.length;
  document.getElementById("count").textContent =
    n === 0 ? "No apps selected" : n === 1 ? "1 app selected" : n + " apps selected";

  const tokens = selectionTokens();
  const name = fileName(tokens);
  const tooLong = name.length > MAX_NAME;
  // notes of the apps that come along too: Rustup brings Visual Studio Build Tools and its license
  const notes = withRequirements(ids).map(({ id, neededBy }) => ({ app: state.apps.find((a) => a.id === id), neededBy }))
    .filter(({ app }) => app && app.note)
    .map(({ app, neededBy }) => app.name + (neededBy ? " (needed by " + nameOf(neededBy) + ")" : "") + ": " + app.note);
  if (tooLong) notes.unshift("That's too many apps for one file name. Download apps.txt and run: inicia install -f apps.txt");
  else if (tokens.some((t) => t === "all" || t.startsWith("cat-") || t.startsWith("suite-"))) {
    notes.unshift("To keep the file's name short, it names whole categories (or the whole catalog): it installs "
      + "every app in them when it runs, including any added to the catalog later. For exactly these apps, use apps.txt.");
  }
  const note = document.getElementById("note");
  note.hidden = notes.length === 0;
  note.textContent = notes.join(" ");
  setLink(document.getElementById("get"), n > 0 && !tooLong ? EXE : null, name);

  if (listUrl) URL.revokeObjectURL(listUrl);
  listUrl = n > 0 ? URL.createObjectURL(new Blob(["# made with the inicia picker\n" + ids.join("\n") + "\n"],
    { type: "text/plain" })) : null;
  setLink(document.getElementById("list"), listUrl, "apps.txt");
  document.getElementById("copy").disabled = n === 0;

  document.getElementById("select-all").disabled = n === state.apps.length;
  document.getElementById("clear-all").disabled = n === 0;
  for (const button of document.querySelectorAll("[data-category]")) {
    const all = state.categories.get(button.dataset.category).every((a) => state.selected.has(a.id));
    button.textContent = all ? "Clear" : "Select all";
    button.setAttribute("aria-label", (all ? "Clear " : "Select all in ") + button.dataset.category);
  }

  saveSelection(ids);

  // the selection lives in the address, so a link to the page shares it
  const hash = n > 0 ? "#" + tokens.join(",") : "";
  if (location.hash !== hash && !(hash === "" && location.hash === "#apps-heading")) {
    history.replaceState(null, "", hash || location.pathname + location.search);
  }
}

// Picks are kept in this browser's localStorage (never sent anywhere, unlike a cookie), so they're
// there on the next visit. "Forget my picks" removes them.
const SAVED = "inicia-picks";

function savedSelection() {
  try { return JSON.parse(localStorage.getItem(SAVED) || "[]"); } catch { return []; }
}

function saveSelection(ids) {
  try {
    if (ids.length) localStorage.setItem(SAVED, JSON.stringify(ids));
    else localStorage.removeItem(SAVED);
  } catch { /* storage blocked: nothing is kept */ }
  document.getElementById("saved").hidden = ids.length === 0;
}

function forgetSelection() {
  try { localStorage.removeItem(SAVED); } catch { /* storage blocked */ }
  select(state.apps, false);
}

async function copyCommand() {
  const button = document.getElementById("copy");
  const text = "inicia install " + selectionTokens().join(" ");
  try {
    await navigator.clipboard.writeText(text);
    button.textContent = "Copied";
  } catch {
    window.prompt("Copy this command:", text);
  }
  setTimeout(() => { button.textContent = "Copy command"; }, 1500);
}

/** The ids an address like #cat-media,git stands for, the way the exe expands them. */
function expand(tokens) {
  const ids = [];
  for (const token of tokens) {
    if (token === "all") ids.push(...state.apps.map((a) => a.id));
    else if (token.startsWith("cat-")) ids.push(...state.apps.filter((a) => categoryToken(a.category || "Other") === token).map((a) => a.id));
    else if (token.startsWith("suite-")) ids.push(...state.apps.filter((a) => a.suite && suiteToken(a.suite) === token).map((a) => a.id));
    else ids.push(token);
  }
  return ids;
}

// --- search, view, and the apps inicia doesn't have ----------------------------------------

// only a view the visitor picked is stored; the old key also held the default, saved on every visit
const VIEW = "inicia-view-choice";
let excluded = [];

function matches(app, words) {
  const text = [app.id, app.name, app.description || "", app.category || "", app.suite || ""].join(" ").toLowerCase();
  return words.every((w) => text.includes(w));
}

function filter() {
  const query = document.getElementById("search").value.trim().toLowerCase();
  const words = query.split(/\s+/).filter(Boolean);
  let shown = 0;
  for (const app of state.apps) {
    const card = document.getElementById("app-" + app.id).closest(".app");
    const show = !words.length || matches(app, words);
    card.hidden = !show;
    if (show) shown++;
  }
  for (const fieldset of document.querySelectorAll(".category")) {
    fieldset.hidden = ![...fieldset.querySelectorAll(".app")].some((c) => !c.hidden);
  }
  const noMatch = document.getElementById("no-match");
  noMatch.replaceChildren();
  const missing = words.length ? excluded.filter((x) => words.some((w) => x.name.toLowerCase().includes(w))) : [];
  for (const x of missing) {
    noMatch.append(el("p", {}, el("strong", {}, x.name), " isn't in inicia: " + x.reason));
  }
  if (words.length && shown === 0 && !missing.length) {
    const link = el("a", { href: "https://github.com/adriandeleon/inicia/issues/new?labels=app+suggestion&title="
      + encodeURIComponent("Suggest an app: " + query) }, "suggest it");
    noMatch.append(el("p", {}, "Nothing matches \u201c" + query + "\u201d. Missing an app? You can ", link, "."));
  }
  noMatch.hidden = !noMatch.childElementCount;
}

function setView(view) {
  document.getElementById("apps").classList.toggle("compact", view === "compact");
  // a tooltip only where the row hides the details: the cards show them already
  for (const label of document.querySelectorAll("#apps label.app")) {
    if (view === "compact") label.title = label.dataset.tip;
    else label.removeAttribute("title");
  }
  document.getElementById("view-cards").setAttribute("aria-pressed", String(view !== "compact"));
  document.getElementById("view-compact").setAttribute("aria-pressed", String(view === "compact"));
}

function pickView(view) {
  setView(view);
  try { localStorage.setItem(VIEW, view); } catch { /* storage blocked */ }
}

async function showLatest() {
  const list = document.getElementById("latest");
  let items;
  try { items = await inicia.json("news.json"); } catch { return; }
  const byId = new Map(state.apps.map((a) => [a.id, a]));
  const format = new Intl.DateTimeFormat(undefined, { month: "short", day: "numeric", timeZone: "UTC" });
  for (const item of [...items].sort((a, b) => b.date.localeCompare(a.date)).slice(0, 5)) {
    const apps = (item.apps || []).map((id) => byId.get(id)).filter(Boolean);
    list.append(el("li", {},
      el("time", { datetime: item.date }, format.format(new Date(item.date + "T00:00:00Z"))),
      el("a", { href: "news.html" }, item.title),
      apps.length ? el("span", { class: "latest-apps" }, " · " + apps.slice(0, 4).map((a) => a.name).join(", ")
        + (apps.length > 4 ? " and " + (apps.length - 4) + " more" : "")) : null));
  }
}

function showNext() {
  const ids = selectedIds();
  if (!ids.length) return;
  document.getElementById("next-file").textContent = fileName(selectionTokens());
  const link = document.getElementById("next-link");
  link.href = location.href;
  link.textContent = location.href;
  const dialog = document.getElementById("next");
  if (typeof dialog.showModal === "function") dialog.showModal();
}

async function main() {
  const status = document.getElementById("status");
  try {
    [state.apps, state.icons] = await Promise.all([inicia.loadCatalog(), inicia.loadIcons()]);
  } catch (e) {
    status.textContent = "The catalog couldn't be loaded (" + e.message + ").";
    return;
  }
  const known = new Set(state.apps.map((a) => a.id));
  // a shared link wins; otherwise this browser's saved picks
  const fromLink = expand(decodeURIComponent(location.hash.slice(1)).split(",")).filter((id) => known.has(id));
  for (const id of fromLink.length ? fromLink : savedSelection()) {
    if (known.has(id)) state.selected.add(id);
  }
  try { excluded = await inicia.json("excluded.json"); } catch { excluded = []; }
  status.hidden = true;
  render();
  document.getElementById("tools").hidden = false;
  document.getElementById("search").addEventListener("input", filter);
  document.getElementById("view-compact").addEventListener("click", () => pickView("compact"));
  document.getElementById("view-cards").addEventListener("click", () => pickView("cards"));
  let view = "compact";
  try { view = localStorage.getItem(VIEW) === "cards" ? "cards" : "compact"; } catch { /* storage blocked */ }
  setView(view);
  document.getElementById("get").addEventListener("click", (e) => {
    // the download starts by itself; the panel says what to do with it
    if (e.currentTarget.getAttribute("aria-disabled") !== "true") setTimeout(showNext, 300);
  });
  showLatest();
  document.getElementById("copy").addEventListener("click", copyCommand);
  document.getElementById("select-all").addEventListener("click", () => select(state.apps, true));
  document.getElementById("clear-all").addEventListener("click", () => select(state.apps, false));
  document.getElementById("forget").addEventListener("click", forgetSelection);
  // a link to this same page with other picks (#7zip,vlc) changes only the address's hash
  window.addEventListener("hashchange", () => {
    const ids = expand(decodeURIComponent(location.hash.slice(1)).split(",")).filter((id) => known.has(id));
    if (!ids.length) return;
    state.selected.clear();
    select(state.apps.filter((a) => ids.includes(a.id)), true);
    for (const app of state.apps) document.getElementById("app-" + app.id).checked = state.selected.has(app.id);
  });
  for (const id of ["get", "list"]) {
    document.getElementById(id).addEventListener("click", (e) => {
      if (e.currentTarget.getAttribute("aria-disabled") === "true") e.preventDefault();
    });
  }
  update();
}

main();
