// @ts-check

/**
 * @typedef {{ width: number, height: number, pixel_width: number, pixel_height: number,
 *             refresh_hz: number | null, hidpi: boolean, scale_percent: number | null }} ScreenView
 * @typedef {"macos" | "windows" | "linux" | "other"} Platform
 * @typedef {{ name: string, platform: Platform | null, local: boolean }} PortOwner
 * @typedef {{ label: string, code: number, kind: "dp" | "hdmi" | "usb_c" | "other",
 *             active: boolean, owners: PortOwner[] }} InputButton
 * @typedef {{ name: string, platform: Platform | null, local: boolean, online: boolean,
 *             port: string | null, active: boolean }} ComputerView
 * @typedef {{ id: string, name: string, serial: string | null, subtitle: string,
 *             screen: ScreenView | null, current_input: number | null,
 *             current_label: string | null, inputs: InputButton[], computers: ComputerView[] | null,
 *             preferred: boolean }} DisplayView
 * @typedef {{ revision: number, request: number, phase: string, busy: boolean,
 *             target: string | null, message: string | null }} Handoff
 * @typedef {{ displays: DisplayView[], config_error: string | null }} Snapshot
 * @typedef {{ kind: "confirmed", code: number, label: string } | { kind: "left_local", label: string }} SwitchOutcome
 * @typedef {{ name: string | null, hotkey: string | null, error: string | null,
 *             input_code_configured: boolean }} AgentStatus
 * @typedef {{ name: string, fingerprint: string, paired_at: number, platform: Platform | null,
 *             input_code: number | null,
 *             wol_mac: string | null, last_ip: string | null, port: number | null }} PairedPeer
 * @typedef {{ id: number, peer: string, fingerprint: string, platform: Platform | null, ip: string | null,
 *             awaiting_me: boolean }} PairingSession
 * @typedef {{ name: string, fingerprint: string | null, address: string }} Candidate
 * @typedef {{ ac: boolean | null, battery: number | null, charging: boolean | null, locked: boolean | null }} DeviceStatus
 * @typedef {{ peer: PairedPeer, online: boolean, holding: boolean, share_status: boolean, status: DeviceStatus | null,
 *             status_age_secs: number | null, last_seen_secs: number | null }} PairedStatus
 * @typedef {{ me: string, fingerprint: string, paired: PairedStatus[],
 *             sessions: PairingSession[], candidates: Candidate[] }} Devices
 * @typedef {{control:boolean,follow:boolean,output:boolean}} PhonePermissions
 * @typedef {{id:number, fingerprint:string, name:string, code:string}} PhoneRequest
 * @typedef {{pending:PhoneRequest|null, online:boolean, following:boolean, output:string|null, hdmi1_available:boolean, hdmi1_enabled:boolean, wake_enabled:boolean, wake_saved:boolean,
 *    grant:{name:string,fingerprint:string,share_status?:boolean,sleep?:boolean,target:{fingerprint:string}|null,permissions:PhonePermissions}|null}} PhoneView
 * @typedef {{ files: number, dirs: number, total_bytes: number, names: string[] }} OfferSummary
 * @typedef {{ id: number, peer: string, direction: "send" | "receive",
 *             phase: "preparing" | "waking" | "offered" | "pending" | "transferring" | "done" | "failed" | "rejected" | "canceled",
 *             received?: number, failed?: number, reason?: string, by_peer?: boolean,
 *             summary: OfferSummary, done_bytes: number, location: string | null, seen: boolean,
 *             can_retry: boolean, reveal: string | null }} FileSession
 * @typedef {{ percent: number, source: string }} SliderView
 * @typedef {{ brightness: SliderView | null, volume: SliderView | null,
 *             brightness_error: string | null, volume_error: string | null, muted: boolean | null }} LevelsCard
 * @typedef {"brightness" | "volume"} SliderControl
 * @typedef {{ name: string, platform: Platform | null, fingerprint: string, online: boolean }} SendTarget
 * @typedef {{ revision: string | null, count: number, names: string[], targets: SendTarget[] }} PendingSend
 */

const tauri = /** @type {any} */ (window).__TAURI__;
/** @type {<T>(cmd: string, args?: object) => Promise<T>} */
const invoke = tauri.core.invoke;

const SELECTED_KEY = "deskbaton.display";
const NOTICE_TTL_MS = 3000;
const LEVEL_SEND_MS = 100;

const PORT_PATHS = {
  dp: '<path d="M2 2h26v7l-4 3H2z"/>',
  hdmi: '<path d="M2 2h26v6l-3 4H5l-3-4z"/>',
  usb_c: '<rect x="4" y="2.5" width="22" height="9" rx="4.5"/>',
  other: '<rect x="3" y="2.5" width="24" height="9" rx="1.5"/>',
};

const STATUS_ICONS = {
  Lock: '<svg aria-hidden="true" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect width="18" height="11" x="3" y="11" rx="2" ry="2"/><path d="M7 11V7a5 5 0 0 1 10 0v4"/></svg>',
  LockOpen: '<svg aria-hidden="true" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect width="18" height="11" x="3" y="11" rx="2" ry="2"/><path d="M7 11V7a5 5 0 0 1 9.9-1"/></svg>',
  Plug: '<svg aria-hidden="true" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M12 22v-5"/><path d="M15 8V2"/><path d="M17 8a1 1 0 0 1 1 1v4a4 4 0 0 1-4 4h-4a4 4 0 0 1-4-4V9a1 1 0 0 1 1-1z"/><path d="M9 8V2"/></svg>',
  Unplug: '<svg aria-hidden="true" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="m19 5 3-3"/><path d="m2 22 3-3"/><path d="M6.3 20.3a2.4 2.4 0 0 0 3.4 0L12 18l-6-6-2.3 2.3a2.4 2.4 0 0 0 0 3.4Z"/><path d="M7.5 13.5 10 11"/><path d="M10.5 16.5 13 14"/><path d="m12 6 6 6 2.3-2.3a2.4 2.4 0 0 0 0-3.4l-2.6-2.6a2.4 2.4 0 0 0-3.4 0Z"/></svg>',
  Battery: '<svg aria-hidden="true" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M 22 14 L 22 10"/><rect x="2" y="6" width="16" height="12" rx="2"/></svg>',
  BatteryLow: '<svg aria-hidden="true" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M22 14v-4"/><path d="M6 14v-4"/><rect x="2" y="6" width="16" height="12" rx="2"/></svg>',
  BatteryMedium: '<svg aria-hidden="true" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M10 14v-4"/><path d="M22 14v-4"/><path d="M6 14v-4"/><rect x="2" y="6" width="16" height="12" rx="2"/></svg>',
  BatteryFull: '<svg aria-hidden="true" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M10 10v4"/><path d="M14 10v4"/><path d="M22 14v-4"/><path d="M6 10v4"/><rect x="2" y="6" width="16" height="12" rx="2"/></svg>',
  BatteryCharging: '<svg aria-hidden="true" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="m11 7-3 5h4l-3 5"/><path d="M14.856 6H16a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2h-2.935"/><path d="M22 14v-4"/><path d="M5.14 18H4a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2h2.936"/></svg>',
};

const LAPTOP_ICON = '<svg aria-hidden="true" class="lucide lucide-laptop" xmlns="http://www.w3.org/2000/svg" width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" > <path d="M20 16V7a2 2 0 0 0-2-2H6a2 2 0 0 0-2 2v9m16 0H4m16 0 1.28 2.55a1 1 0 0 1-.9 1.45H3.62a1 1 0 0 1-.9-1.45L4 16" /> </svg>';
const MONITOR_ICON = '<svg aria-hidden="true" class="lucide lucide-monitor" xmlns="http://www.w3.org/2000/svg" width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" > <rect width="20" height="14" x="2" y="3" rx="2" /> <line x1="8" x2="16" y1="21" y2="21" /> <line x1="12" x2="12" y1="17" y2="21" /> </svg>';

/** @type {Record<string, string>} */
const PLATFORM_NAMES = { macos: "macOS", windows: "Windows", linux: "Linux" };

/** @param {PortOwner} o */
const ownerName = (o) => (o.local ? "本机" : o.name);

/** @param {PortOwner[]} owners */
const ownerNames = (owners) => owners.map(ownerName).join("、");

/** @param {PortOwner[]} owners */
const ownerPlatforms = (owners) =>
  [...new Set(owners.map((o) => (o.platform ? PLATFORM_NAMES[o.platform] : undefined)).filter(Boolean))].join(" / ");

const state = {
  /** @type {DisplayView[]} */
  displays: [],
  /** @type {string | null} */
  selectedId: localStorage.getItem(SELECTED_KEY),
  /** @type {string | null} */
  configError: null,
  loading: false,
  /** @type {number | null} 正在切换的目标编码 */
  pending: null,
  /** @type {Map<string, number>} 本机切走后，各显示器被切到的编码 */
  leftTo: new Map(),
  /** @type {{ tone: "idle" | "ok" | "err", text: string, keep?: boolean } | null} 覆盖默认状态行的一次性提示 */
  notice: null,
  /** @type {AgentStatus | null} */
  agent: null,
  /** @type {string | null} */
  version: null,
  /** @type {{ kind: "idle" | "available" | "installing", version: string | null, checking: boolean }} */
  update: { kind: "idle", version: null, checking: false },
  /** @type {Devices | null} */
  devices: null,
  /** @type {PhoneView|null} */
  phone: null,
  /** @type {string | null} 读取设备失败的原因 */
  devicesError: null,
  /** @type {Set<string>} 正在发起配对的地址 */
  pairing: new Set(),
  /** @type {string | null} 点过一次「移除」、等待再次确认的设备指纹 */
  removing: null,
  /** @type {Handoff | null} */
  handoff: null,
  /** @type {string | null} 命令应答前防止重复提交 */
  submitting: null,
  /** @type {string | null} */
  handoffError: null,
  /** @type {FileSession[]} */
  files: [],
  /** @type {{ key: string, count: number }[]} */
  clipboardPending: [],
  /** @type {PendingSend | null} 从系统菜单发起、等用户选目标的发送 */
  pick: null,
  levels: {
    /** @type {string | null} `card` 对应的显示器 */
    id: null,
    /** @type {LevelsCard | null} 最近一次读到或写成功的值 */
    card: null,
    /** @type {string | null} 读取失败的原因 */
    error: null,
    /** @type {SliderControl | null} 拖动中不重建滑条，也不用读到的值覆盖 */
    dragging: null,
    writing: 0,
    seq: 0,
  },
};

/** @param {string} id */
const $ = (id) => /** @type {HTMLElement} */ (document.getElementById(id));

/**
 * @param {string} tag
 * @param {Record<string, any>} [props]
 * @param {...(Node | string | null | undefined | false)} children
 */
function h(tag, props = {}, ...children) {
  const el = document.createElement(tag);
  for (const [key, value] of Object.entries(props)) {
    if (key === "class") el.className = value;
    else if (key.startsWith("on")) el.addEventListener(key.slice(2), value);
    else if (value === true) el.setAttribute(key, "");
    else if (value !== false && value != null) el.setAttribute(key, String(value));
  }
  for (const child of children) {
    if (child) el.append(child);
  }
  return el;
}

function selected() {
  return state.displays.find((d) => d.id === state.selectedId) ?? null;
}

/**
 * 本机读不到显示器时，心跳报告持棒的对端。
 * @param {DisplayView | null} d
 */
function remoteHolder(d) {
  if (!d || d.current_input != null) return null;
  return d.computers?.find((c) => c.active && !c.local) ?? null;
}

/** @param {boolean} [fresh] 重新探测亮度路径 */
async function refresh(fresh = false) {
  if (handoffBusy()) return;
  const revision = state.handoff?.revision;
  state.loading = true;
  render();
  try {
    /** @type {Snapshot} */
    const snapshot = await invoke("list_displays");
    if (handoffBusy() || revision !== state.handoff?.revision) return;
    state.displays = snapshot.displays;
    state.configError = snapshot.config_error;
    if (!selected()) {
      const fallback = state.displays.find((d) => d.preferred) ?? state.displays[0];
      state.selectedId = fallback?.id ?? null;
    }
    for (const d of state.displays) {
      if (d.current_input != null) state.leftTo.delete(d.id);
    }
    if (state.notice && !state.notice.keep) state.notice = null;
  } catch (e) {
    state.notice = { tone: "err", text: String(e) };
  } finally {
    state.loading = false;
    render();
  }
  loadLevels(fresh);
}

/** @param {boolean} [fresh] */
async function loadLevels(fresh = false) {
  const lv = state.levels;
  const d = selected();
  if (lv.id !== (d?.id ?? null) || d?.current_input == null) {
    lv.id = d?.id ?? null;
    lv.card = null;
    lv.error = null;
    lv.dragging = null;
  } else if (lv.dragging || lv.writing) {
    return;
  }
  const seq = ++lv.seq;
  if (!d || d.current_input == null) return;
  try {
    /** @type {LevelsCard} */
    const card = await invoke("read_levels", { id: d.id, fresh });
    if (seq !== lv.seq || lv.dragging) return;
    lv.card = card;
    lv.error = null;
  } catch (e) {
    if (seq !== lv.seq) return;
    lv.card = null;
    lv.error = String(e);
  }
  render();
}

/**
 * @param {string} id
 * @param {SliderControl | "mute"} control
 * @param {number} value
 * @returns {Promise<void>}
 */
async function setLevel(id, control, value) {
  const lv = state.levels;
  lv.seq++;
  lv.writing++;
  try {
    await invoke("set_level", { id, control, value });
  } catch (e) {
    state.notice = { tone: "err", text: String(e) };
    throw e;
  } finally {
    lv.writing--;
  }
}

/** @param {DisplayView} display @param {InputButton} input */
async function switchTo(display, input) {
  if (handoffBusy() || state.pending != null || input.active) return;
  state.pending = input.code;
  state.notice = { tone: "idle", text: `正在切到 ${input.label}…` };
  render();
  try {
    /** @type {SwitchOutcome} */
    const outcome = await invoke("switch_input", { id: display.id, code: input.code });
    state.pending = null;
    if (outcome.kind === "confirmed") {
      state.notice = { tone: "ok", text: `已切到 ${outcome.label}` };
      await refresh();
      state.notice = { tone: "ok", text: `已切到 ${outcome.label}` };
    } else {
      state.leftTo.set(display.id, input.code);
      display.current_input = null;
      display.current_label = null;
      for (const b of display.inputs) b.active = false;
      state.notice = { tone: "idle", text: `已切到 ${outcome.label}，画面已离开本机` };
    }
  } catch (e) {
    state.pending = null;
    state.notice = { tone: "err", text: String(e) };
  }
  render();
}

function handoffBusy() {
  return state.submitting != null || !!state.handoff?.busy;
}

/** @param {Handoff} progress */
function applyHandoff(progress) {
  if (state.handoff && progress.revision < state.handoff.revision) return;
  if (state.handoff?.revision === progress.revision && !state.handoffError) return;
  state.handoff = progress;
  state.handoffError = null;
  render();
}

async function readHandoff() {
  const previous = state.handoff;
  try {
    applyHandoff(await invoke("handoff_progress"));
  } catch (e) {
    if (previous !== state.handoff) return;
    state.handoff = null;
    state.handoffError = String(e);
    render();
  }
}

/** @param {string} peer */
async function switchToPeer(peer) {
  if (handoffBusy() || state.pending != null) return;
  state.submitting = peer;
  state.handoffError = null;
  render();
  try {
    applyHandoff(await invoke("handoff_to", { peer }));
  } catch (e) {
    state.handoffError = String(e);
  } finally {
    state.submitting = null;
    render();
  }
}

function renderHandoff() {
  const progress = state.handoff;
  const peer = progress?.target ?? state.submitting ?? "另一台电脑";
  /** @type {Record<string, string>} */
  const labels = {
    queued: "正在检查当前输入源…",
    checking: "正在检查当前输入源…",
    waking: `正在唤醒 ${peer}…`,
    reconnecting: `正在重新连接 ${peer}…`,
    preparing: `正在等待 ${peer} 准备接棒…`,
    switching: `正在切换到 ${peer}…`,
    selecting_hdmi1: "正在请求 HDMI 1…",
    confirming: `正在等待 ${peer} 确认接棒…`,
    receiving: `正在接收来自 ${peer} 的交棒…`,
    stopped: "交棒服务已停止，请重新启动 DeskBaton",
  };
  const line = $("handoff-status");
  const phase = state.submitting && !progress?.busy ? "queued" : progress?.phase ?? "idle";
  line.textContent = state.handoffError ?? labels[phase] ?? progress?.message ?? "";
  line.hidden = !line.textContent;
  line.dataset.tone = state.handoffError || phase === "failed" || phase === "stopped" ? "err" : "idle";
}

async function relearnInput() {
  closeMenu();
  try {
    await invoke("relearn_input");
    state.notice = { tone: "idle", text: "已清除本机接口，在本机操作一次键鼠即可重新识别" };
  } catch (e) {
    state.notice = { tone: "err", text: String(e) };
  }
  refresh();
}

/** @param {boolean} open */
function settings(open, manage = false) {
  setPeerDetails(false);
  releaseTransferHeight();
  if (recordingHotkey) finishHotkeyRecord();
  closeMenu();
  state.removing = null;
  $("home").hidden = open;
  if (open) refreshWakeAdvice();
  $("settings").hidden = !open;
  $("settings").scrollTop = 0;
  /** @type {HTMLDetailsElement} */ ($("manage")).open = manage;
  render();
}

function render() {
  const d = selected();
  renderHead(d);
  renderHandoff();
  renderPeerStatus();
  renderPorts(d);
  renderLevels(d);
  renderTransfers();
  renderDevices();
  renderFoot(d);
  renderMenu();
  renderUpdateRow();
}

/**
 * @typedef {{ kind: "idle" | "available" | "installing", version: string | null }} UpdateStatus
 */

function renderUpdateRow() {
  const btn = /** @type {HTMLButtonElement} */ ($("pref-update"));
  const u = state.update;
  btn.disabled = u.kind === "installing" || u.checking;
  btn.classList.toggle("primary", u.kind === "available" && !u.checking);
  if (u.kind === "installing") btn.textContent = "正在升级…";
  else if (u.checking) btn.textContent = "正在检查更新…";
  else if (u.kind === "available" && u.version) btn.textContent = `升级到 v${u.version}`;
  else btn.textContent = "检查更新";
}

/** @param {UpdateStatus} status */
function applyUpdateStatus(status) {
  state.update = {
    kind: status.kind,
    version: status.version,
    checking: state.update.checking,
  };
}

async function refreshUpdate() {
  try {
    applyUpdateStatus(/** @type {UpdateStatus} */ (await invoke("update_status")));
  } catch (e) {
    logUpdateError(e);
  }
}

/** @param {unknown} e */
function invokeErrorText(e) {
  if (typeof e === "string") return e;
  if (e && typeof e === "object" && "message" in e && typeof e.message === "string" && e.message) {
    return e.message;
  }
  return String(e);
}

/** @param {unknown} e */
function logUpdateError(e) {
  const text = invokeErrorText(e);
  setNotice({ tone: "err", text, keep: true }, updateNoticeTtl(text));
}

let noticeTimer = 0;
let noticeGen = 0;

/**
 * @param {{ tone: "idle" | "ok" | "err", text: string, keep?: boolean }} notice
 * @param {number} [ttlMs]
 */
function setNotice(notice, ttlMs) {
  noticeGen += 1;
  const gen = noticeGen;
  clearTimeout(noticeTimer);
  state.notice = notice;
  if (ttlMs) {
    noticeTimer = setTimeout(() => {
      if (noticeGen !== gen) return;
      state.notice = null;
      render();
    }, ttlMs);
  }
}

/** @param {string} text */
function updateNoticeTtl(text) {
  if (
    text.includes("已是最新版本") ||
    text.includes("检查失败") ||
    text.includes("无法检查更新")
  ) {
    return NOTICE_TTL_MS;
  }
  return 0;
}

/** @param {string} text */
function isUpdateNoticeText(text) {
  return (
    text.includes("检查更新") ||
    text.includes("检查失败") ||
    text.includes("最新版本") ||
    text.includes("发现新版本") ||
    text.includes("无法安装更新") ||
    text.includes("更新包校验失败") ||
    text.includes("正在下载更新") ||
    text.includes("没有可用更新") ||
    text.includes("正在升级")
  );
}

async function onUpdateClick() {
  if (state.update.kind === "installing") return;
  if (state.update.checking) return;
  if (state.update.kind === "available") {
    state.update.kind = "installing";
    render();
    try {
      await invoke("install_update");
    } catch (e) {
      logUpdateError(e);
      await refreshUpdate();
      render();
    }
    return;
  }
  state.update.checking = true;
  setNotice({ tone: "idle", text: "正在检查更新…", keep: true });
  render();
  try {
    applyUpdateStatus(/** @type {UpdateStatus} */ (await invoke("check_update")));
    if (state.update.kind === "idle") {
      setNotice({ tone: "idle", text: "已是最新版本", keep: true }, NOTICE_TTL_MS);
    } else if (state.update.kind === "available" && state.update.version) {
      setNotice({
        tone: "idle",
        text: `发现新版本 v${state.update.version}`,
        keep: true,
      });
    }
  } catch (e) {
    logUpdateError(e);
  } finally {
    state.update.checking = false;
    render();
  }
}

/**
 * @typedef {{ name: string, hostname: string, hotkey: string, notify: boolean, clipboard_sync: boolean,
 *             autostart: boolean, files: { auto_accept: boolean, dir: string } }} PrefsView
 */

let recordingHotkey = false;
/** @type {string} */
let lastHotkey = "";

async function refreshPrefs() {
  try {
    /** @type {PrefsView} */
    const prefs = await invoke("prefs");
    const name = /** @type {HTMLInputElement} */ ($("pref-name"));
    const hotkey = $("pref-hotkey");
    const autostart = /** @type {HTMLInputElement} */ ($("pref-autostart"));
    const notify = /** @type {HTMLInputElement} */ ($("pref-notify"));
    const clipboard = /** @type {HTMLInputElement} */ ($("pref-clipboard"));
    name.placeholder = prefs.hostname;
    if (document.activeElement !== name) name.value = prefs.name;
    lastHotkey = prefs.hotkey;
    $("key").textContent = lastHotkey;
    if (!recordingHotkey) {
      hotkey.textContent = prefs.hotkey;
      hotkey.classList.remove("recording");
    }
    autostart.checked = prefs.autostart;
    notify.checked = prefs.notify;
    clipboard.checked = prefs.clipboard_sync;
    /** @type {HTMLInputElement} */ ($("pref-auto-accept")).checked = prefs.files.auto_accept;
    showReceiveDir(prefs.files.dir);
  } catch (e) {
    state.notice = { tone: "err", text: String(e) };
    render();
  }
}

async function saveName() {
  const name = /** @type {HTMLInputElement} */ ($("pref-name"));
  try {
    await invoke("set_name", { name: name.value });
    state.agent = await invoke("agent_status");
    await Promise.all([refresh(), refreshDevices(), refreshPrefs()]);
  } catch (e) {
    state.notice = { tone: "err", text: String(e) };
    render();
  }
}

async function saveNotify() {
  const on = /** @type {HTMLInputElement} */ ($("pref-notify")).checked;
  try {
    await invoke("set_notify", { notify: on });
  } catch (e) {
    state.notice = { tone: "err", text: String(e) };
    render();
    refreshPrefs();
  }
}

async function saveClipboard() {
  const on = /** @type {HTMLInputElement} */ ($("pref-clipboard")).checked;
  try {
    await invoke("set_clipboard_sync", { clipboardSync: on });
    if (!on && state.pick?.revision != null) { state.pick = null; renderTransfers(); }
  } catch (e) {
    state.notice = { tone: "err", text: String(e) };
    render();
    refreshPrefs();
  }
}

/** @param {string} dir */
function showReceiveDir(dir) {
  const btn = $("pref-receive-dir");
  btn.textContent = dir ? dir.split(/[\\/]/).filter(Boolean).pop() ?? dir : "下载";
  btn.title = dir;
}

async function saveAutoAccept() {
  const on = /** @type {HTMLInputElement} */ ($("pref-auto-accept")).checked;
  try {
    await invoke("set_file_auto_accept", { on });
  } catch (e) {
    state.notice = { tone: "err", text: String(e) };
    render();
    refreshPrefs();
  }
}

async function changeReceiveDir() {
  try {
    /** @type {string | null} */
    const dir = await invoke("set_receive_dir");
    if (dir != null) showReceiveDir(dir);
  } catch (e) {
    state.notice = { tone: "err", text: String(e) };
    render();
  }
}

async function saveAutostart() {
  const on = /** @type {HTMLInputElement} */ ($("pref-autostart")).checked;
  try {
    const enabled = await invoke("set_autostart", { on });
    /** @type {HTMLInputElement} */ ($("pref-autostart")).checked = enabled;
  } catch (e) {
    state.notice = { tone: "err", text: String(e) };
    render();
    refreshPrefs();
  }
}

/** @param {KeyboardEvent} e */
function comboFromEvent(e) {
  if (["Shift", "Control", "Alt", "Meta"].includes(e.key)) return null;
  const mods = [];
  if (e.ctrlKey) mods.push("Ctrl");
  if (e.altKey) mods.push("Alt");
  if (e.metaKey) mods.push("Super");
  if (e.shiftKey) mods.push("Shift");
  if (!e.ctrlKey && !e.altKey && !e.metaKey) return null;
  const key = keyName(e);
  if (!key) return null;
  mods.push(key);
  return mods.join("+");
}

/** @param {KeyboardEvent} e */
function keyName(e) {
  const code = e.code;
  if (code === "Space") return "Space";
  if (code.startsWith("Key") && code.length === 4) return code.slice(3);
  if (code.startsWith("Digit") && code.length === 6) return code.slice(5);
  if (/^F\d{1,2}$/.test(code)) return code;
  /** @type {Record<string, string>} */
  const named = {
    ArrowUp: "Up",
    ArrowDown: "Down",
    ArrowLeft: "Left",
    ArrowRight: "Right",
    Enter: "Return",
    Tab: "Tab",
    Backspace: "Backspace",
    Minus: "Minus",
    Equal: "Equal",
  };
  return named[code] ?? null;
}

async function startHotkeyRecord() {
  if (recordingHotkey) return;
  recordingHotkey = true;
  const btn = $("pref-hotkey");
  btn.textContent = "按下新热键…";
  btn.classList.add("recording");
  try {
    await invoke("suspend_hotkey");
  } catch (e) {
    recordingHotkey = false;
    btn.classList.remove("recording");
    btn.textContent = lastHotkey;
    state.notice = { tone: "err", text: String(e) };
    render();
  }
}

async function finishHotkeyRecord(combo = "") {
  if (!recordingHotkey) return;
  recordingHotkey = false;
  const btn = /** @type {HTMLButtonElement} */ ($("pref-hotkey"));
  btn.disabled = true;
  btn.classList.remove("recording");
  let saved = false;
  let error = "";
  try {
    if (combo) {
      lastHotkey = await invoke("set_hotkey", { hotkey: combo });
      saved = true;
      $("key").textContent = lastHotkey;
      state.agent = await invoke("agent_status");
    }
  } catch (e) {
    error = String(e);
  }
  if (!saved) {
    try {
      await invoke("resume_hotkey");
    } catch (e) {
      error = [error, `无法恢复原热键，${e}`].filter(Boolean).join("。");
    }
  }
  btn.textContent = lastHotkey;
  btn.disabled = false;
  if (error) state.notice = { tone: "err", text: error };
  render();
}

async function refreshWakeAdvice() {
  /** @type {string[]} */
  const advice = await invoke("wake_advice").catch(() => []);
  $("wake-check").hidden = !advice.length;
  $("wake-advice").replaceChildren(...advice.map(text => h("div", {}, text)));
  $("wake-setup").textContent = advice.length ? "合盖使用前，请在设置中查看「合盖唤醒检查」。" : "";
  render();
}

let deviceRequest = 0;
let statusRequest = 0;

async function refreshPeerStatus() {
  const previous = state.devices;
  if (!previous) return;
  const request = ++statusRequest;
  try {
    /** @type {Devices} */
    const next = await invoke("list_devices");
    if (request !== statusRequest || state.devices !== previous) return;
    if (previous.paired.length !== next.paired.length || next.paired.some((row, i) =>
      row.peer.fingerprint !== previous.paired[i].peer.fingerprint ||
      row.peer.name !== previous.paired[i].peer.name || row.online !== previous.paired[i].online)) {
      scheduleDevices();
      return;
    }
    previous.paired = next.paired;
  } catch {
    if (request !== statusRequest || state.devices !== previous) return;
    for (const row of previous.paired) row.status = null;
  }
  renderPeerStatus();
}

async function refreshDevices() {
  refreshPhone();
  const request = ++deviceRequest;
  try {
    /** @type {Devices} */
    const next = await invoke("list_devices");
    if (request !== deviceRequest) return;
    state.devices = next;
    state.clipboardPending = await invoke("clipboard_pending").catch(() => []);
    state.devicesError = null;
    for (const c of state.devices.candidates) {
      if (state.devices.sessions.some((s) => s.peer === c.name)) state.pairing.delete(c.address);
    }
  } catch (e) {
    if (request !== deviceRequest) return;
    state.devices = null;
    state.devicesError = String(e);
  }
  render();
}

let devicesTimer = 0;
function scheduleDevices() {
  clearTimeout(devicesTimer);
  devicesTimer = setTimeout(refreshDevices, 80);
}

/** @param {PairingSession} session @param {boolean} accept */
async function decide(session, accept) {
  try {
    await invoke("confirm_pairing", { session: session.id, accept });
  } catch (e) {
    state.notice = { tone: "err", text: String(e) };
  }
  scheduleDevices();
}

/** @param {Candidate} c */
async function pair(c) {
  state.pairing.add(c.address);
  state.notice = { tone: "idle", text: `正在连接 ${c.name}…` };
  render();
  try {
    await invoke("pair_device", { address: c.address, fingerprint: c.fingerprint });
  } catch (e) {
    state.pairing.delete(c.address);
    state.notice = { tone: "err", text: String(e) };
  }
  setTimeout(() => {
    state.pairing.delete(c.address);
    render();
  }, 8000);
  render();
}

/** @param {PairedPeer} peer */
async function unpair(peer) {
  if (state.removing !== peer.fingerprint) {
    state.removing = peer.fingerprint;
    render();
    return;
  }
  state.removing = null;
  try {
    await invoke("unpair_device", { fingerprint: peer.fingerprint });
    state.notice = { tone: "idle", text: `已取消与 ${peer.name} 的配对` };
  } catch (e) {
    state.notice = { tone: "err", text: String(e) };
  }
  scheduleDevices();
}

/* ---------- 文件快传 ---------- */

/** 发送方的结果卡片停留多久后自动收起。 */
const SEND_RESULT_TTL_MS = 5000;
const REVEAL_LABEL = navigator.userAgent.includes("Windows") ? "在资源管理器中显示" : "在访达中显示";

/** @param {number} n */
function fmtBytes(n) {
  const units = ["B", "KB", "MB", "GB", "TB"];
  let i = 0;
  let v = n;
  while (v >= 1024 && i < units.length - 1) {
    v /= 1024;
    i += 1;
  }
  return `${i === 0 ? v : v.toFixed(v >= 100 ? 0 : 1)} ${units[i]}`;
}

/** @param {OfferSummary} s */
function summaryText(s) {
  const parts = [`${s.files} 个文件`];
  if (s.dirs > 0) parts.push(`${s.dirs} 个文件夹`);
  parts.push(fmtBytes(s.total_bytes));
  return parts.join(" · ");
}

/** @type {Record<string, string>} */
const REJECT_TEXT = {
  declined: "对方拒绝了接收",
  no_space: "对方磁盘空间不足",
  unavailable: "对方没有打开面板，无法确认接收",
  error: "对方无法接收",
};

/** @type {Map<string, number>} */
const dismissTimers = new Map();

/** @param {FileSession} s */
const sessionKey = (s) => `${s.peer}/${s.id}`;

async function refreshFiles() {
  try {
    state.files = await invoke("file_sessions");
  } catch {
    state.files = [];
  }
  for (const s of state.files) {
    const key = sessionKey(s);
    const fullySent = s.phase === "done" && (s.failed ?? 0) === 0;
    const transient = s.direction === "send" && (fullySent || s.phase === "canceled");
    if (transient && !dismissTimers.has(key)) {
      dismissTimers.set(
        key,
        setTimeout(() => {
          dismissTimers.delete(key);
          dismissFile(s);
        }, SEND_RESULT_TTL_MS),
      );
    }
  }
  preserveTransferHeight();
  render();
  if (document.hasFocus()) markFilesSeen();
}

let filesTimer = 0;
function scheduleFiles() {
  clearTimeout(filesTimer);
  filesTimer = setTimeout(refreshFiles, 60);
}

function markFilesSeen() {
  const unseen = state.files.some((s) => s.direction === "receive" && s.phase === "done" && !s.seen);
  if (unseen) invoke("mark_files_seen").catch(() => {});
}

let pickRequest = 0;
async function refreshPick() {
  const request = ++pickRequest;
  try {
    /** @type {PendingSend | null} */
    const next = await invoke("pending_send");
    if (request !== pickRequest || sending) return;
    if (next?.revision !== state.pick?.revision) expandedPick = false;
    state.pick = next;
  } catch {
    state.pick = null;
  }
  preserveTransferHeight();
  render();
}

/** @param {string} cmd @param {FileSession} s */
async function fileAction(cmd, s) {
  try {
    await invoke(cmd, { peer: s.peer, id: s.id });
  } catch (e) {
    state.notice = { tone: "err", text: String(e) };
  }
  scheduleFiles();
}

/** @param {FileSession} s */
const dismissFile = (s) => fileAction("dismiss_file", s);

/** @param {number} done @param {number} total */
function progressBar(done, total) {
  const pct = total > 0 ? Math.min(100, Math.round((done / total) * 100)) : 100;
  const bar = h("div", { class: "bar" }, h("i", {}));
  /** @type {HTMLElement} */ (bar.firstChild).style.width = `${pct}%`;
  return { bar, pct };
}

/** @param {FileSession} s */
function transferCard(s) {
  const send = s.direction === "send";
  const names = s.summary.names.join("、");
  const summary = summaryText(s.summary);
  const button = (/** @type {string} */ label, /** @type {() => void} */ onclick, primary = false) =>
    h("button", { class: primary ? "btn primary" : "btn", onclick }, label);
  const cancel = h("button", {
    class: "btn",
    onclick: (/** @type {MouseEvent} */ e) => {
      if (e.detail < 2) fileAction("cancel_file", s);
    },
  }, "取消");
  const reveal = (/** @type {string | null | undefined} */ path) =>
    path ? button(REVEAL_LABEL, () => invoke("reveal_path", { path })) : null;
  /** @type {string} */
  let tone = "";
  /** @type {string} */
  let kicker = "";
  /** @type {string} */
  let title = "";
  /** @type {string} */
  let meta = summary;
  /** @type {number | null} */
  let pct = null;
  /** @type {HTMLElement | null} */
  let bar = null;
  /** @type {(Node | null)[]} */
  let actions = [];
  let terminal = false;
  switch (s.phase) {
    case "preparing":
      tone = "wait";
      kicker = "准备";
      title = `正在准备发给 ${s.peer} 的文件`;
      meta = "正在统计文件大小";
      actions = [cancel];
      break;
    case "waking":
      tone = "wait";
      kicker = "唤醒";
      title = `正在唤醒 ${s.peer}`;
      bar = h("div", { class: "bar wait" }, h("i", { "aria-hidden": "true" }));
      actions = [cancel];
      break;
    case "offered":
      tone = "wait";
      kicker = "等待";
      title = `等 ${s.peer} 接收`;
      bar = h("div", { class: "bar wait" }, h("i", { "aria-hidden": "true" }));
      actions = [h("button", {
        class: "btn primary", disabled: handoffBusy() || state.pending != null,
        onclick: () => switchToPeer(s.peer),
      }, "切过去"), cancel];
      break;
    case "pending":
      tone = "live";
      kicker = "待确认";
      title = `${s.peer} 发来文件`;
      actions = [
        button("拒绝", () => fileAction("reject_file", s)),
        button("接收", () => fileAction("accept_file", s), true),
      ];
      break;
    case "transferring": {
      const p = progressBar(s.done_bytes, s.summary.total_bytes);
      tone = "live";
      kicker = send ? "发送中" : "接收中";
      title = send ? `正在发给 ${s.peer}` : `正在接收 ${s.peer} 的文件`;
      meta = `${fmtBytes(s.done_bytes)} / ${fmtBytes(s.summary.total_bytes)}`;
      pct = p.pct;
      bar = p.bar;
      actions = [cancel];
      break;
    }
    case "done": {
      const received = s.received ?? 0;
      const failed = s.failed ?? 0;
      const partial = failed > 0;
      tone = partial ? "err" : "ok";
      terminal = true;
      if (send) {
        kicker = partial ? "部分送达" : "已送达";
        title = `已发给 ${s.peer}`;
        meta = partial ? `${received} / ${received + failed} 个文件，其余失败` : `${received} 个文件`;
      } else {
        kicker = partial ? "部分收到" : "已收到";
        title = `来自 ${s.peer}`;
        meta = partial ? `${failed} 个未能收下` : `${received} 个文件`;
        actions = [reveal(s.location)];
      }
      break;
    }
    case "failed":
      tone = "err";
      terminal = true;
      kicker = send ? "未送达" : "未收下";
      title = send ? `没能发给 ${s.peer}` : `没能收下 ${s.peer} 的文件`;
      meta = s.reason ?? "";
      if (s.can_retry && s.done_bytes) meta += " · 重新发送可能产生同名副本";
      actions = [reveal(s.reveal), s.can_retry ? button(s.done_bytes ? "重新发送全部" : "重试", () => retryFile(s), true) : null];
      break;
    case "rejected":
      tone = "err";
      terminal = true;
      kicker = "已拒绝";
      title = send ? `${s.peer} 未接收` : "未接收";
      meta = send ? (REJECT_TEXT[s.reason ?? "error"] ?? REJECT_TEXT.error) : `来自 ${s.peer}`;
      if (!send && s.reason === "no_space") meta = "磁盘空间不足，未接收";
      break;
    case "canceled":
      tone = "wait";
      terminal = true;
      kicker = "已取消";
      title = s.by_peer ? (send ? `${s.peer} 取消了接收` : `${s.peer} 取消了发送`) : "已取消";
      meta = summary;
      break;
  }
  const close = terminal
    ? h("button", { class: "btn ghost xfer-close", title: "收起", onclick: () => dismissFile(s) }, "×")
    : null;
  return h(
    "div",
    { class: ["transfer", tone].filter(Boolean).join(" ") },
    h(
      "div",
      { class: "xfer-top" },
      h("span", { class: "kicker" }, kicker),
      h("b", { title }, title),
      pct != null ? h("span", { class: "pct" }, `${pct}%`) : null,
      close,
    ),
    names ? h("div", { class: "xfer-names", title: names }, names) : null,
    bar,
    h("div", { class: "xfer-meta", title: meta }, meta),
    actions.some(Boolean) ? h("div", { class: "xfer-actions" }, ...actions) : null,
  );
}

/** @param {FileSession} s */
function retryFile(s) {
  fileAction("retry_file", s);
}

let expandedPick = false;
let sending = false;
let expandedJobs = false;

/** @param {PendingSend} pick @param {SendTarget} target */
async function submitPick(pick, target) {
  if (sending || state.pick !== pick) return;
  sending = true;
  ++pickRequest;
  state.pick = null;
  expandedPick = false;
  render();
  try {
    await invoke("send_pending", {
      peer: target.name,
      fingerprint: target.fingerprint,
      online: target.online,
      revision: pick.revision,
    });
    scheduleFiles();
  } catch (e) {
    setNotice({ tone: "err", text: String(e) }, NOTICE_TTL_MS);
    sending = false;
    await refreshPick();
  } finally {
    sending = false;
    render();
  }
}

function pickCard() {
  if (sending) return h("div", { class: "pair-request" }, "正在准备文件…");
  const pick = state.pick;
  if (!pick) return null;
  const copied = pick.revision != null;
  const single = pick.targets.length === 1;
  const targets = pick.targets.map((t) => h("button", {
    class: single ? "btn primary" : "btn",
    title: t.online ? "在线" : "离线，将先唤醒",
    onclick: () => submitPick(pick, t),
  }, (t.online ? "发送到 " : "唤醒并发给 ") + t.name));
  const summary = h("button", {
    class: "info", "aria-expanded": String(expandedPick),
    onclick: () => {
      expandedPick = !expandedPick;
      renderTransfers();
      const button = $("transfers").querySelector("button.info");
      if (button instanceof HTMLButtonElement) button.focus({ preventScroll: true });
    },
  }, h("strong", {}, pick.count === 1 ? pick.names[0] : (copied ? "已复制 " : "发送 ") + pick.count + " 项"),
  h("small", {}, pick.count === 1 ? (copied ? "已复制文件" : "请选择目标") : pick.names[0] + (expandedPick ? " 等 · 收起" : " 等 · 明细")));
  const close = h("button", {
    class:"btn ghost close", "aria-label":copied ? "收起" : "取消",
    onclick: async () => {
      ++pickRequest;
      state.pick = null;
      expandedPick = false;
      render();
      await invoke("discard_pending", { revision: pick.revision }).catch(() => {});
    },
  }, "×");
  return h("div",{class:"pair-request transfer quick"},
    h("div",{class:"summary"},summary,single ? targets[0] : null,close),
    single ? null : h("div",{class:"choices"},...targets),
    expandedPick ? h("ul",{},...pick.names.map(name => h("li",{},name))) : null,
  );
}

function renderTransfers() {
  const box = $("transfers");
  const files = state.files;
  const cards = [
    ...files.filter(s => s.phase === "pending").map(transferCard),
    pickCard(),
    ...files.filter(s => s.phase !== "pending" && s.phase !== "done").reverse().map(transferCard),
    ...files.filter(s => s.phase === "done").reverse().map(transferCard),
  ].filter(Boolean);
  if (cards.length <= 2) expandedJobs = false;
  const visible = expandedJobs ? cards : cards.slice(0, 2);
  if (cards.length > 2) visible.push(h("button", {
    class:"btn ghost", onclick: () => { expandedJobs = !expandedJobs; renderTransfers(); },
  }, expandedJobs ? "收起其他传输" : "另有 " + (cards.length - 2) + " 项传输"));
  box.replaceChildren(.../** @type {Node[]} */ (visible));
  box.hidden = !cards.length;
}


/** @param {{ fingerprint: string, name: string }} peer */
function clipCount(peer) {
  const key = peer.fingerprint || peer.name;
  return state.clipboardPending.find((row) => row.key === key)?.count ?? 0;
}

/** @param {boolean} online @param {number} count */
function presence(online, count) {
  const base = online ? "在线" : "离线";
  return count > 0 ? `${base} · ${count} 条待发出` : base;
}

/**
 * @param {{ key: string, count: number }[]} a
 * @param {{ key: string, count: number }[]} b
 */
function samePending(a, b) {
  return a.length === b.length && a.every((row, i) => row.key === b[i].key && row.count === b[i].count);
}

/** @param {number} age */
function relativeAge(age) {
  if (age < 10) return "刚刚";
  if (age < 60) return age + " 秒前";
  if (age < 3600) return Math.floor(age / 60) + " 分钟前";
  if (age < 86400) return Math.floor(age / 3600) + " 小时前";
  return Math.floor(age / 86400) + " 天前";
}

/** @param {number | null} percent */
function batteryIcon(percent) {
  if (percent == null || percent < 10) return STATUS_ICONS.Battery;
  if (percent < 35) return STATUS_ICONS.BatteryLow;
  if (percent < 75) return STATUS_ICONS.BatteryMedium;
  return STATUS_ICONS.BatteryFull;
}

/** @param {PairedStatus} row */
function peerReadings(row) {
  const { online, status: s, last_seen_secs: seen, status_age_secs: age } = row;
  /** @type {string[][]} */
  const fields = [["电脑", row.peer.name]];
  /** @type {string[][]} */
  const parts = [];
  if (!online) {
    fields.push(["连接", "已断开"]);
    if (seen != null) parts.push(["", "上次在线 · " + relativeAge(seen)]);
  } else if (!s) {
    if (age != null) parts.push(["", "状态暂未更新"]);
  } else {
    if (s.locked != null) {
      const lock = s.locked ? "已锁屏" : "已解锁";
      fields.push(["会话", lock]);
      parts.push([s.locked ? STATUS_ICONS.Lock : STATUS_ICONS.LockOpen, lock]);
    }
    if (s.ac != null) fields.push(["供电", s.ac ? "已接电" : "使用电池"]);
    if (s.charging) parts.push([STATUS_ICONS.BatteryCharging, "充电中"]);
    else if (s.ac != null) parts.push([s.ac ? STATUS_ICONS.Plug : STATUS_ICONS.Unplug, s.ac ? "已接电" : "使用电池"]);
    if (s.battery != null) {
      fields.push(["电池", s.battery + "%" + (s.charging ? " · 充电中" : "")]);
      parts.push([batteryIcon(s.battery), s.battery + "%"]);
    }
    if (!parts.length) parts.push(["", "暂时读不到状态"]);
  }
  if (age != null) fields.push(["最近更新", relativeAge(age)]);
  return { brief: parts.map(([, text]) => text).join(" · "), fields, parts };
}

/** @param {Platform | null} platform */
function computerIcon(platform) {
  return platform === "macos" ? LAPTOP_ICON : MONITOR_ICON;
}

/** @param {boolean} open */
function setPeerDetails(open) {
  $("peer-status").setAttribute("aria-expanded", String(open));
  $("peer-fields").hidden = !open;
  if (open) $("peer-fields").scrollTop = 0;
}

/** @param {PairedStatus | undefined} row */
function renderDestination(row) {
  const d = selected();
  const computers = d?.computers;
  const local = computers?.find(c => c.local);
  const target = computers?.find(c => !c.local);
  const pair = computers?.length === 2 && local && target && row?.peer.name === target.name;
  const readings = row && peerReadings(row);
  const card = $("destination");
  const box = $("peer-status");
  const button = /** @type {HTMLButtonElement} */ ($("switch-peer"));
  const busy = handoffBusy();
  $("computers-card").classList.toggle("duo", !!pair);
  card.hidden = !pair && !readings?.brief;
  button.hidden = !pair;
  if (box.dataset.peer !== row?.peer.fingerprint || busy || card.hidden) setPeerDetails(false);
  $("levels").hidden = !d && card.hidden;
  box.dataset.peer = row?.peer.fingerprint ?? "";
  if (!row || !readings || card.hidden) return;

  const { name, platform } = row.peer;
  const system = platform ? PLATFORM_NAMES[platform] ?? "其它系统" : "电脑";
  const port = pair ? target.port : null;
  const fields = readings.fields;
  fields.splice(1, 0, ["系统", system]);
  if (port) fields.push(["接口", port]);
  $("peer-fields").replaceChildren(...fields.map(([key, value]) =>
    h("div", {}, h("dt", {}, key), h("dd", {}, value))));
  $("peer-icon").innerHTML = computerIcon(platform);
  $("peer-name").textContent = name;
  $("peer-name").title = name;
  $("peer-online").textContent = row.online ? "在线" : "离线";
  $("peer-online").classList.toggle("online", row.online);
  const brief = $("peer-brief");
  if (!readings.parts.length) readings.parts.push(["", [system, port].filter(Boolean).join(" · ")]);
  brief.replaceChildren(...readings.parts.map(([icon, text]) => {
    const part = h("span", {}, text);
    if (icon) part.insertAdjacentHTML("afterbegin", icon);
    return part;
  }));
  if (!pair) return;

  const active = !busy && target.active && (row.online || d?.current_input != null);
  const here = local.active && !busy;
  $("local-line").classList.toggle("current", here);
  $("local-icon").innerHTML = computerIcon(local.platform);
  $("local-name").textContent = (here ? "当前 · " : "本机 · ") + local.name;
  $("local-name").title = local.name;
  $("local-system").textContent = local.platform ? PLATFORM_NAMES[local.platform] ?? "" : "";
  const label = busy ? $("handoff-status").textContent || "正在切换…" :
    active ? "当前画面" : "切换到 " + name;
  $("switch-label").textContent = label;
  button.title = label;
  button.disabled = busy || active || state.pending != null;
  button.classList.toggle("busy", busy);
  button.onclick = () => switchToPeer(name);
}

function renderPeerStatus() {
  const peers = state.devices?.paired ?? [];
  renderDestination(peers.length === 1 ? peers[0] : undefined);
  for (const item of peers) {
    const group = document.getElementById("device-" + item.peer.fingerprint);
    if (!group) continue;
    const line = group.querySelector(".peer-readings");
    const input = group.querySelector("input");
    if (line) line.textContent = peerReadings(item).brief;
    if (input && !input.disabled) input.checked = item.share_status;
  }
}

/** @param {PairedStatus} row */
function shareStatusSwitch({peer, share_status}) {
  const input = /** @type {HTMLInputElement} */ (h("input", {
    type: "checkbox", role: "switch", checked: share_status,
    "aria-label": "向 " + peer.name + " 共享本机状态",
  }));
  input.onchange = async () => {
    input.disabled = true;
    try {
      await invoke("set_share_status", { fingerprint: peer.fingerprint, enabled: input.checked });
    } catch (e) {
      input.checked = !input.checked;
      state.notice = { tone: "err", text: String(e) };
      renderFoot(selected());
    } finally {
      input.disabled = false;
      refreshPeerStatus();
    }
  };
  return h("label", { class: "pref share-status" },
    h("span", {}, "共享本机状态", h("small", {}, "供电、电量和锁屏状态")), input);
}

let phoneRevision=0;
async function refreshPhone(){
  const request = ++phoneRevision;
  const next = await invoke("phone_status").catch(() => null);
  if (request !== phoneRevision) return;
  state.phone = next;
  renderDevices();
  requestFit();
}

/** @type {{id:number,target:string,permissions:PhonePermissions}|null} */
let phoneDraft = null;

/** @param {PhoneRequest} request @param {PairedStatus[]} paired */
function phoneRequest(request, paired) {
  const targets = paired.filter(({peer})=>peer.platform==="macos" || peer.platform==="windows");
  if (phoneDraft?.id !== request.id) {
    phoneDraft = { id:request.id, target:targets.length===1 ? targets[0].peer.fingerprint : "",
      permissions:{control:false,follow:false,output:false} };
  }
  const draft=phoneDraft;
  const picker=/** @type {HTMLSelectElement} */(h("select", {"aria-label":"允许交棒的目标电脑"},
    h("option", {value:""}, "只查看当前电脑"),
    ...targets.map(({peer})=>h("option",{value:peer.fingerprint},peer.name))));
  picker.value=draft.target;
  /** @param {keyof PhonePermissions} key @param {string} text */
  const option=(key,text)=>{
    const input=/** @type {HTMLInputElement} */(h("input", {type:"checkbox", checked:draft.permissions[key],
      disabled:key!=="output" && !picker.value}));
    input.onchange=()=>{draft.permissions[key]=input.checked;};
    return h("label",{},input,text);
  };
  picker.onchange=()=>{
    draft.target=picker.value;
    draft.permissions.control=false;
    draft.permissions.follow=false;
    renderDevices();
  };
  /** @param {boolean} accept */
  const decide=async(accept)=>{
    const approval={id:request.id, code:request.code, fingerprint:request.fingerprint,
      target:picker.value || null,permissions:draft.permissions};
    try {
      await invoke("decide_phone",{approval,accept});
      phoneDraft=null;
    } catch(e) {
      setNotice({tone:"err",text:String(e)},5000);
    }
    await refreshPhone();
  };
  return h("div",{class:"pair-request phone-request"},
    h("div",{class:"pair-head"},h("span",{},"手机配对"),h("b",{},request.name)),
    h("strong",{},request.code.slice(0,3)+" "+request.code.slice(3)),
    h("p",{},"与手机核对上方数字。配对后允许查看当前电脑。"),
    h("label",{},"指定电脑",picker),
    option("control","允许交棒，含按需唤醒和 Windows 离线直切"),
    option("follow","允许手机在前台跟随电脑切换音源"),
    option("output","共享本机默认声音输出名称"),
    h("div",{class:"pair-foot"},h("small",{},"不共享剪贴板和文件"),
      h("button",{class:"btn",onclick:()=>decide(false)},"拒绝"),
      h("button",{class:"btn primary",onclick:()=>decide(true)},"核对并授权")));
}

/** @param {PhoneView} phone @param {string} fingerprint @param {"hdmi1" | "wake" | "status" | "sleep"} action */
function phoneSwitch(phone, fingerprint, action) {
  const options = {
    status: {title: "与手机共享本机状态", checked: !!phone.grant?.share_status,
      hint: "手机打开时显示锁屏、供电和电量"},
    wake: {title: "允许手机唤醒本机", checked: phone.wake_enabled,
      hint: phone.wake_saved ? "已保存网卡地址，关闭后手机联网时删除"
        : phone.wake_enabled ? "等待手机保存本机网卡地址" : "手机会保存本机网卡地址，可在局域网内唤醒"},
    sleep: {title: "允许手机让本机睡眠", checked: !!phone.grant?.sleep,
      hint: "手机上确认后执行，交棒、传输或更新中不可用"},
    hdmi1: {title: "玩 Switch · 允许切到 HDMI 1", checked: phone.hdmi1_enabled,
      hint: phone.hdmi1_available ? "返回时让 Switch 休眠，必要时按显示器按键" : "请检查 HDMI 1 预设和显示器 KVM 模式"},
  };
  const {title, checked, hint} = options[action];
  const input = /** @type {HTMLInputElement} */ (h("input", {
    type: "checkbox", role: "switch", checked,
    disabled: action === "hdmi1" && !phone.hdmi1_available, "aria-label": title,
  }));
  input.onchange = async () => {
    input.disabled = true;
    try {
      await invoke("set_phone_" + action, { fingerprint, enabled: input.checked });
    } catch (e) {
      setNotice({ tone: "err", text: String(e) }, 5000);
    }
    await refreshPhone();
  };
  return h("label", { class: "pref share-status" },
    h("span", {}, title, h("small", {}, hint)), input);
}

/** @param {HTMLElement} box @param {HTMLElement} list */
function renderPhone(box,list){
  const phone=state.phone, grant=phone?.grant;
  const strip=$("phone-link");
  strip.hidden=!grant;
  if (phone?.pending) box.append(phoneRequest(phone.pending,state.devices?.paired??[]));
  if(!phone || !grant){
    if(phone && !phone.pending) list.append(h("div",{class:"phone-setup"},
      h("b",{},"手机联动"), h("small",{},"在手机「设备与联动」中选择这台电脑配对。")));
    return;
  }
  const target=state.devices?.paired.find(p=>p.peer.fingerprint===grant.target?.fingerprint)?.peer.name;
  const status=phone.following?"联动就绪":!phone.online?"手机离线":grant.target&&!target?"目标已变更":"已连接";
  strip.classList.toggle("ready",phone.following);
  $("phone-label").textContent=grant.name+" · "+status;
  $("phone-output").hidden=!phone.output;
  $("phone-output").textContent=phone.output?"系统输出 · "+phone.output:"";
  strip.onclick=()=>settings(true,true);
  const removing=state.removing===grant.fingerprint;
  const revoke=async()=>{
    if(!removing){state.removing=grant.fingerprint;renderDevices();return;}
    state.removing=null;
    try{ await invoke("revoke_phone",{fingerprint:grant.fingerprint}); }
    catch(e){setNotice({tone:"err",text:String(e)},5000);}
    await refreshPhone();
  };
  const rights=["查看画面归属",grant.permissions.control&&target&&("交给 "+target),
    grant.permissions.follow&&"音箱跟随",grant.permissions.output&&"输出名称"].filter(Boolean);
  list.append(h("div",{class:"paired-device phone-device"},
    h("div",{class:"device"+(phone.online?" online":"")},h("i",{class:"dot"}),
      h("div",{class:"who"},h("b",{},grant.name),h("small",{},"手机 · "+status)),
      h("button",{class:"btn ghost"+(removing?" danger":""),onclick:revoke},removing?"确认解除":"解除配对")),
    h("div",{class:"peer-readings"},rights.join(" · ")),
    phoneSwitch(phone, grant.fingerprint, "status"),
    grant.permissions.control && phoneSwitch(phone, grant.fingerprint, "wake"),
    grant.permissions.control && phoneSwitch(phone, grant.fingerprint, "sleep"),
    grant.permissions.control && phoneSwitch(phone, grant.fingerprint, "hdmi1")));
}

function renderDevices() {
  const box = $("pairing");
  const list = $("device-list");
  box.replaceChildren();
  list.replaceChildren();
  const devices = state.devices;
  renderPhone(box,list);
  $("devices-sub").textContent = devices ? `${devices.paired.length} 台电脑${state.phone?.grant ? " · 1 部手机" : ""}` : "局域网";
  $("wake-setup").hidden = !$("wake-setup").textContent || !devices || !!devices.paired.length;
  $("connect").hidden = !devices || !!devices.paired.length || !!devices.sessions.length;
  if (!devices) {
    const text = state.devicesError ?? state.agent?.error ?? "正在启动…";
    list.append(h("div", { class: "empty" }, text));
    return;
  }
  for (const s of devices.sessions) {
    const about = [s.platform ? PLATFORM_NAMES[s.platform] : null, s.ip].filter(Boolean).join(" · ");
    box.append(
      h(
        "div",
        { class: "pair-request" },
        h("div", { class: "pair-head" }, h("span", {}, "请求连接"), h("b", {}, s.peer)),
        h(
          "div",
          { class: "pair-foot" },
          h("small", {}, s.awaiting_me ? about || "同意后即可在两台电脑间切换" : "等待对方同意…"),
          s.awaiting_me ? h("button", { class: "btn", onclick: () => decide(s, false) }, "拒绝") : null,
          s.awaiting_me ? h("button", { class: "btn primary", onclick: () => decide(s, true) }, "同意") : null,
        ),
      ),
    );
  }
  for (const row of devices.paired) {
    const { peer, online } = row;
    const sub = [peer.last_ip, peer.wol_mac].filter(Boolean).join(" · ") || "尚未记下地址";
    const pending = clipCount(peer);
    const removing = state.removing === peer.fingerprint;
    const group = h("div", { class: "paired-device", id: "device-" + peer.fingerprint });
    group.append(
      h(
        "div",
        {
          class: "device" + (online ? " online" : ""),
        },
        h("i", { class: "dot" }),
        h("div", { class: "who" }, h("b", {}, peer.name), h("small", {}, sub)),
        h("span", { class: "state" + (pending ? " pending" : "") }, presence(online, pending)),
        h(
          "button",
          { class: "btn ghost" + (removing ? " danger" : ""), title: "取消配对", onclick: () => unpair(peer) },
          removing ? "确认移除" : "移除",
        ),
      ),
      h("div", { class: "peer-readings" }, peerReadings(row).brief),
      shareStatusSwitch(row),
    );
    list.append(group);
  }
  for (const c of devices.candidates) {
    if (devices.sessions.some((s) => s.peer === c.name)) continue;
    const busy = state.pairing.has(c.address);
    list.append(
      h(
        "div",
        { class: "device candidate" },
        h("i", { class: "dot" }),
        h("div", { class: "who" }, h("b", {}, c.name), h("small", {}, c.address)),
        h("span", { class: "state" }, c.fingerprint ? "可配对" : "配置中的对端"),
        h("button", { class: "btn", disabled: busy, onclick: () => pair(c) }, busy ? "连接中" : "连接"),
      ),
    );
  }
  if (devices.paired.length === 0 && devices.candidates.length === 0 && devices.sessions.length === 0) {
    list.append(h("div", { class: "empty" }, "局域网里还没有发现其他开着 DeskBaton 的设备"));
  }
}

/** @param {DisplayView | null} d */
function renderHead(d) {
  $("name").textContent = d?.name ?? "DeskBaton";
  const screen = d?.screen;
  $("more").title = d?.subtitle || "选择或刷新显示器";
  $("subtitle").textContent = screen
    ? [`${screen.width} × ${screen.height}`, screen.hidpi && "HiDPI",
       screen.scale_percent && screen.scale_percent !== 100 && `${screen.scale_percent}%`,
       screen.refresh_hz && `${screen.refresh_hz} Hz`].filter(Boolean).join(" · ")
    : d
    ? d.subtitle
    : state.loading
      ? "正在读取显示器…"
      : "未发现支持 DDC/CI 的外接显示器";
}

/** @param {DisplayView | null} d */
function renderPorts(d) {
  const ports = $("ports");
  ports.replaceChildren();
  const computers = d?.computers;
  ports.classList.toggle("computers", !!computers);
  $("ports-title").textContent = computers ? "切换电脑" : "输入源";
  $("ports-sub").textContent = computers ? "" : "DDC/CI · VCP 0x60";
  if (!d) {
    ports.append(h("div", { class: "empty" }, state.loading ? "正在读取…" : "没有可切换的显示器"));
    return;
  }
  if (computers) {
    if ($("switch-peer").hidden) renderComputers(ports, computers);
    return;
  }
  const leftTo = state.leftTo.get(d.id);
  for (const input of d.inputs) {
    const pending = state.pending === input.code;
    const switched = !input.active && leftTo === input.code;
    const code = `0x${input.code.toString(16).toUpperCase().padStart(2, "0")}`;
    const platforms = ownerPlatforms(input.owners);
    const who = input.owners.map((o) => (o.platform ? `${o.name}（${PLATFORM_NAMES[o.platform] ?? "其它系统"}）` : o.name));
    const button = h(
      "button",
      {
        class: ["port", input.active || switched ? "on" : "", pending ? "pending" : ""].join(" "),
        disabled: handoffBusy() || state.pending != null,
        title: [code, ...who].join(" · "),
        onclick: () => switchTo(d, input),
      },
      h("i", { class: "led" }),
      switched ? h("span", { class: "tag" }, "已切到") : null,
    );
    button.insertAdjacentHTML("beforeend", `<svg viewBox="0 0 30 14">${PORT_PATHS[input.kind]}</svg>`);
    button.append(input.label);
    if (input.owners.length > 0) {
      button.append(
        h("span", { class: "owner" }, h("b", {}, ownerNames(input.owners)), platforms ? h("small", {}, platforms) : null),
      );
    }
    ports.append(button);
  }
}

const LEVEL_ICONS = {
  brightness: '<circle cx="12" cy="12" r="4.5"/><path d="M12 2v2m0 16v2M2 12h2m16 0h2M5 5l1.5 1.5m11 11L19 19M5 19l1.5-1.5m11-11L19 5"/>',
  volume: '<path d="M3 9h4l5-4v14l-5-4H3z"/><path class="waves" d="M15.5 9a4.5 4.5 0 0 1 0 6m3-9a8.5 8.5 0 0 1 0 12"/><path class="cross" d="m16 9.5 5 5m0-5-5 5"/>',
};

const muteSwitch = /** @type {HTMLInputElement} */ ($("mute-switch"));
muteSwitch.addEventListener("click", async (event) => {
  const { id, card } = state.levels;
  if (!id || card?.muted == null || muteSwitch.hasAttribute("aria-disabled")) {
    event.preventDefault();
    return;
  }
  const muted = muteSwitch.checked;
  // 写入期间保留键盘焦点，阻止重复切换。
  muteSwitch.setAttribute("aria-disabled", "true");
  try {
    await setLevel(id, "mute", muted ? 1 : 0);
    card.muted = muted;
  } catch {
    if (state.levels.card === card) muteSwitch.checked = !muted;
    render();
  } finally {
    muteSwitch.removeAttribute("aria-disabled");
  }
});

/** @param {DisplayView | null} d */
function renderLevels(d) {
  const card = $("levels");
  const lv = state.levels;
  if ((lv.dragging || lv.writing) && lv.id === d?.id && d?.current_input != null) return;
  const away = d?.current_input == null;
  card.classList.toggle("off", away);
  const rows = $("level-rows");
  const ready = lv.id === d?.id ? lv.card : null;
  $("level-mute").hidden = away || ready?.muted == null;
  muteSwitch.checked = !!ready?.muted;
  if (!d || away) {
    rows.replaceChildren(h("div", { class: "empty" }, d ? "画面不在本机，无法调节" : "未发现显示器，无法调节"));
  } else if (lv.id === d.id && lv.error) {
    rows.replaceChildren(h("div", { class: "empty err" }, lv.error));
  } else if (!ready) {
    rows.replaceChildren(h("div", { class: "empty" }, "正在读取…"));
  } else {
    rows.replaceChildren(
      levelRow(d.id, ready, "brightness", "亮度", ready.brightness_error ?? "这台显示器不支持调亮度"),
      levelRow(d.id, ready, "volume", "音量", ready.volume_error ?? "系统默认输出不支持调节音量"),
    );
  }
}

/**
 * @param {string} id
 * @param {LevelsCard} card
 * @param {SliderControl} control
 * @param {string} label
 * @param {string} unsupported
 */
function levelRow(id, card, control, label, unsupported) {
  const slider = card[control];
  const name = slider?.source === "DDC" ? "DDC 亮度" : slider?.source ?? label;
  const software = name === "软件调光";
  const caption = h("span", { class: software ? "name software" : "name", title: name }, software ? name : label);
  caption.insertAdjacentHTML("afterbegin", `<svg aria-hidden="true" viewBox="0 0 24 24">${LEVEL_ICONS[control]}</svg>`);
  if (!slider) {
    return h("div", { class: "level" }, caption, h("span", { class: "none" }, unsupported));
  }
  const value = h("span", { class: "value", "aria-hidden": "true" });
  const input = /** @type {HTMLInputElement} */ (
    h("input", { type: "range", min: 0, max: 100, step: 1, value: slider.percent, "aria-label": name })
  );
  const paint = () => {
    const percent = `${input.value}%`;
    input.style.setProperty("--fill", percent);
    input.setAttribute("aria-valuetext", percent);
    value.textContent = percent;
  };
  paint();
  let sentAt = 0;
  let timer = 0;
  let sending = false;
  /** @type {number | null} */
  let queued = null;
  // 一次只发一个请求，避免阻塞线程的执行顺序把松手值覆盖。
  const send = async () => {
    clearTimeout(timer);
    timer = 0;
    queued = Number(input.value);
    if (sending) return;
    sending = true;
    while (queued != null && state.levels.card === card) {
      /** @type {number} */
      const percent = queued;
      queued = null;
      sentAt = Date.now();
      try {
        await setLevel(id, control, percent);
        slider.percent = percent;
        if (queued === percent) queued = null;
      } catch {
        if (state.levels.dragging !== control && queued == null) {
          input.value = String(slider.percent);
          paint();
          render();
        }
      }
    }
    sending = false;
  };
  input.addEventListener("input", () => {
    state.levels.dragging = control;
    paint();
    const wait = LEVEL_SEND_MS - (Date.now() - sentAt);
    if (wait <= 0) send();
    else if (!timer) timer = setTimeout(send, wait);
  });
  input.addEventListener("change", () => {
    state.levels.dragging = null;
    send();
  });
  return h("div", { class: "level" }, caption, input, value);
}

/** @param {HTMLElement} box @param {ComputerView[]} computers */
function renderComputers(box, computers) {
  for (const c of computers) {
    const online = state.devices?.paired.find(({ peer }) => peer.name === c.name)?.online ?? c.online;
    const status = c.local ? "本机" : online ? "在线" : "离线";
    const platform = c.platform ? PLATFORM_NAMES[c.platform] ?? "其它系统" : null;
    const busy = handoffBusy();
    const pending = busy && (state.submitting ?? state.handoff?.target) === c.name;
    const active = c.active && !busy && (c.local || online || selected()?.current_input != null);
    const button = h(
      "button",
      {
        class: ["port", "computer", active ? "on" : "", !c.local ? "remote" : "", !c.local && !online ? "offline" : "", pending ? "pending" : ""].join(" "),
        disabled: c.local || active || busy || state.pending != null,
        "aria-pressed": String(active),
        title: [c.name, platform, c.port ?? "接口未识别"].filter(Boolean).join(" · "),
        onclick: () => switchToPeer(c.name),
      },
      h("i", { class: "led" }),
    );
    button.insertAdjacentHTML("beforeend", c.local ? LAPTOP_ICON : MONITOR_ICON);
    button.append(
      h("span", { class: "name" }, c.name),
      h("span", { class: "owner" }, h("b", {}, status), h("small", {}, platform ?? "电脑")),
    );
    box.append(button);
  }
}

/** @param {DisplayView | null} d */
function renderFoot(d) {
  const status = $("status");
  const holder = remoteHolder(d);
  let tone = "idle";
  let text;
  if (state.notice) {
    ({ tone, text } = state.notice);
  } else if (state.loading) {
    text = "正在读取…";
  } else if (state.configError) {
    tone = "err";
    text = state.configError;
  } else if (state.agent?.error) {
    tone = "err";
    text = state.agent.error;
  } else if (!d) {
    text = "未发现显示器";
  } else if (d.current_input != null) {
    tone = "ok";
    text = "DDC 正常";
  } else if (holder) {
    text = `画面在 ${holder.name}，本机读不到输入源`;
  } else {
    text = "无法确认当前输入源";
  }
  $("footer").hidden = !$("settings").hidden && !state.notice;
  $("key").hidden = !$("settings").hidden;
  status.dataset.tone = tone;
  status.textContent = text;
  status.title = text;
  const ver = $("version");
  ver.textContent = state.version ? `v${state.version}` : "";
  ver.title = state.version ? `DeskBaton ${state.version}` : "";
}

function renderMenu() {
  const menu = $("menu");
  const items = [];
  if (state.displays.length > 0) {
    items.push(h("div", { class: "menu-label" }, "显示器"));
    for (const d of state.displays) {
      items.push(
        h(
          "button",
          {
            role: "menuitem",
            onclick: () => {
              state.selectedId = d.id;
              localStorage.setItem(SELECTED_KEY, d.id);
              state.notice = null;
              closeMenu();
              render();
              loadLevels();
            },
          },
          h("span", { class: "check" }, d.id === state.selectedId ? "●" : ""),
          d.name,
          d.serial ? h("small", {}, d.serial.slice(-6)) : null,
        ),
      );
    }
    items.push(h("hr"));
  }
  if (state.agent?.name && !state.agent.input_code_configured) {
    items.push(
      h("button", { role: "menuitem", onclick: relearnInput }, h("span", { class: "check" }), "重新识别本机接口"),
    );
  }
  items.push(
    h("button", { role: "menuitem", onclick: () => (closeMenu(), refresh(true)) }, h("span", { class: "check" }), "刷新"),
  );
  menu.replaceChildren(...items);
}

function closeMenu() {
  $("menu").hidden = true;
  $("more").setAttribute("aria-expanded", "false");
}

// Windows 面板向上展开，文件回执自动消失时避免上方按钮滑到指针下。
function preserveTransferHeight() {
  if (!document.documentElement.classList.contains("platform-windows") ||
      $("home").hidden || !document.hasFocus() || !$("panel").matches(":hover")) return;
  const area = $("transfer-area");
  area.style.minHeight = area.getBoundingClientRect().height + "px";
}

function releaseTransferHeight() {
  $("transfer-area").style.minHeight = "";
}

$("panel").addEventListener("mouseleave", releaseTransferHeight);
$("transfers").addEventListener("click", releaseTransferHeight, true);

let fitFrame = 0;

/** @param {Platform} p */
function applyPlatform(p) {
  document.documentElement.classList.add(`platform-${p}`);
}

invoke("host_platform").then(applyPlatform).catch(() => {});

function requestFit() {
  cancelAnimationFrame(fitFrame);
  fitFrame = requestAnimationFrame(() => {
    const panelRect = $("panel").getBoundingClientRect();
    const menu = $("menu");
    const menuRect = menu.getBoundingClientRect();
    const bottom = menu.hidden
      ? panelRect.height
      : Math.max(panelRect.height, menuRect.bottom - panelRect.top);
    const height = Math.ceil(bottom) || 480;
    invoke("fit_panel", { height }).catch(() => {
      invoke("fit_panel", { height }).catch(() => {});
    });
  });
}

// 菜单绝对定位，开合时面板自身尺寸可能不变。
const panelObserver = new ResizeObserver(requestFit);
panelObserver.observe($("panel"), { box: "border-box" });
panelObserver.observe($("menu"), { box: "border-box" });

$("gear").addEventListener("click", () => { settings(true); $("back").focus(); });
$("peer-status").addEventListener("click", () => setPeerDetails($("peer-fields").hidden));
$("back").addEventListener("click", () => { settings(false); $("gear").focus(); });
$("connect").addEventListener("click", () => settings(true, true));
$("quit").addEventListener("click", () => invoke("quit"));

$("more").addEventListener("click", (e) => {
  e.stopPropagation();
  const menu = $("menu");
  menu.hidden = !menu.hidden;
  $("more").setAttribute("aria-expanded", String(!menu.hidden));
});

document.addEventListener("click", (e) => {
  if (!$("menu").hidden && !$("menu").contains(/** @type {Node} */ (e.target))) closeMenu();
});


document.addEventListener("keydown", (e) => {
  if (recordingHotkey) {
    e.preventDefault();
    e.stopPropagation();
    if (e.key === "Escape") {
      finishHotkeyRecord();
      return;
    }
    const combo = comboFromEvent(e);
    if (combo) finishHotkeyRecord(combo);
    return;
  }
  if (e.key === "Escape") {
    if (!$("menu").hidden) closeMenu();
    else if (!$("peer-fields").hidden) { setPeerDetails(false); $("peer-status").focus(); }
    else if (state.removing) { state.removing = null; render(); }
    else if (!$("settings").hidden) $("back").click();
    else if (expandedPick) { expandedPick = false; releaseTransferHeight(); render(); }
    else if (state.pick && state.pick.revision == null) {
      const button = $("transfers").querySelector("button.close");
      if (button instanceof HTMLButtonElement) button.click();
    }
    else invoke("hide_panel").catch(() => {});
  }
});

$("pref-name").addEventListener("change", saveName);
$("pref-name").addEventListener("keydown", (e) => {
  if (e.key === "Enter") {
    e.preventDefault();
    /** @type {HTMLInputElement} */ ($("pref-name")).blur();
  }
});
$("pref-hotkey").addEventListener("click", startHotkeyRecord);
$("pref-notify").addEventListener("change", saveNotify);
$("pref-clipboard").addEventListener("change", saveClipboard);
$("pref-autostart").addEventListener("change", saveAutostart);
$("pref-auto-accept").addEventListener("change", saveAutoAccept);
$("pref-receive-dir").addEventListener("click", changeReceiveDir);
$("pref-update").addEventListener("click", onUpdateClick);
window.addEventListener("blur", () => {
  if (recordingHotkey) finishHotkeyRecord();
});
window.addEventListener("focus", markFilesSeen);

const listening = tauri.event.listen("handoff-changed", (/** @type {{ payload: Handoff }} */ event) => {
  applyHandoff(event.payload);
});

// 前端恢复或事件丢失时只补读内存快照，不轮询显示器。
setInterval(() => {
  if (state.handoff?.busy) readHandoff();
}, 1000);

async function refreshPanel() {
  await listening.catch(() => {});
  await readHandoff();
  if (state.pending == null) refresh();
}

tauri.event.listen("panel-will-show", () => {
  settings(false);
  requestFit();
  refreshPanel();
  refreshDevices();
  refreshPrefs();
  refreshFiles();
  refreshPick();
});

tauri.event.listen("panel-hidden", () => settings(false));

tauri.event.listen("panel-shown", () => {
  if (!document.documentElement.classList.contains("platform-windows")) {
    refreshPanel();
    refreshDevices();
    refreshPrefs();
    refreshFiles();
    refreshPick();
  }
});

tauri.event.listen("files-changed", scheduleFiles);

tauri.event.listen("files-focus", () => {
  settings(false);
  refreshFiles();
  refreshPick();
});

tauri.event.listen("send-pick", refreshPick);

let displaysTimer = 0;
// 合并短时间内的多次变化，少读 DDC；正在读取或切换时顺延，不丢掉这次变化。
function scheduleDisplays() {
  clearTimeout(displaysTimer);
  displaysTimer = setTimeout(() => {
    if (handoffBusy() || state.pending != null || state.loading) scheduleDisplays();
    else refresh();
  }, 600);
}

tauri.event.listen("phone-changed",refreshPhone);
tauri.event.listen("peer-status-changed", refreshPeerStatus);
setInterval(() => {
  if (document.hasFocus() && state.devices?.paired.some(p => p.status_age_secs != null || p.last_seen_secs != null)) {
    refreshPeerStatus();
  }
}, 2000);

tauri.event.listen("devices-changed", () => {
  if (state.pick && document.hasFocus()) refreshPick();
  scheduleDevices();
  // 设备上下线、学到接口、本机或对端持棒状态变化时，显示器和「电脑」卡片都要更新。
  scheduleDisplays();
});

tauri.event.listen("notice", (/** @type {{ payload: string }} */ e) => {
  const text = e.payload;
  setNotice({ tone: "idle", text, keep: isUpdateNoticeText(text) }, updateNoticeTtl(text));
  render();
});

tauri.event.listen("update-available", (/** @type {{ payload: string }} */ e) => {
  state.update.kind = "available";
  state.update.version = e.payload;
  render();
});

tauri.event.listen("update-progress", () => {
  state.update.kind = "installing";
  render();
});

invoke("agent_status")
  .then((/** @type {AgentStatus} */ status) => {
    state.agent = status;
    render();
  })
  .catch(() => {});

invoke("app_version")
  .then((/** @type {string} */ v) => {
    state.version = v;
    render();
  })
  .catch(() => {});

refreshPanel();
refreshWakeAdvice();
refreshDevices();
setInterval(async () => {
  try {
    const rows = await invoke("clipboard_pending");
    if (samePending(state.clipboardPending, rows)) return;
    state.clipboardPending = rows;
    if (state.devices) renderDevices();
  } catch {
    /* 服务还没起来时没有发件箱 */
  }
}, 2000);
refreshPrefs();
refreshFiles();
refreshUpdate().then(() => render());
