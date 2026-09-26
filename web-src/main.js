import 'material-symbols/outlined.css';
import './theme.css';
import './app.css';

// Import Material Web Components. Action buttons use the local current-M3
// implementation in app.css because the stable package buttons still ship
// with the older baseline token set.
import '@material/web/icon/icon.js';
import '@material/web/textfield/filled-text-field.js';
import '@material/web/select/filled-select.js';
import '@material/web/select/select-option.js';

const $ = s => document.querySelector(s);
const $$ = s => [...document.querySelectorAll(s)];

const fmt = t => t ? new Date(t).toLocaleString() : '—';
const size = n => n ? `${(n / 1048576).toFixed(1)} MB` : '—';
const safe = text => {
  const d = document.createElement('div');
  d.textContent = text;
  return d.innerHTML;
};

// Global state
let latestStatus = {};
let masks = [];
let selectedMaskIndex = -1;
let dragInfo = null;
let livePeer = null;
let statsTimer = null;
let videoConfigOptions = [];
const PAGE_SIZE = 48;
const PAGE_ROUTES = ['dashboard', 'events', 'recordings', 'system', 'motion'];
const PAGE_TITLES = ['Dashboard', 'Motion Events', 'Recordings', 'System', 'Motion'];
let eventRows = [];
let recordingRows = [];

// Demo mode support for local development
const DEMO = new URLSearchParams(location.search).get('demo') === '1';
const demoNow = Date.now();
const demoImage = (label, color) => `data:image/svg+xml,${encodeURIComponent(`<svg xmlns="http://www.w3.org/2000/svg" width="640" height="480"><defs><linearGradient id="g" x2="1" y2="1"><stop stop-color="${color}"/><stop offset="1" stop-color="#263238"/></linearGradient></defs><rect width="640" height="480" fill="url(#g)"/><path d="M0 350L180 210l100 80 120-130 240 220v100H0z" fill="rgba(255,255,255,.18)"/><text x="32" y="52" fill="white" font-family="Roboto,Arial" font-size="28">${label}</text><text x="32" y="448" fill="white" opacity=".72" font-family="Roboto,Arial" font-size="18">Nexus Hawk demo frame</text></svg>`)}`;

const demoEvents = [
  { id: 1842, state: 'confirmed', score: 18.73, startedAt: demoNow - 8 * 60000, endedAt: demoNow - 7 * 60000, snapshotUrl: demoImage('Front gate · motion 18.73%', '#006874') },
  { id: 1841, state: 'closed', score: 7.26, startedAt: demoNow - 44 * 60000, endedAt: demoNow - 42 * 60000, snapshotUrl: demoImage('Driveway · motion 7.26%', '#00838f') },
  { id: 1840, state: 'closed', score: 4.91, startedAt: demoNow - 96 * 60000, endedAt: demoNow - 94 * 60000, snapshotUrl: demoImage('Garden · motion 4.91%', '#0097a7') }
];

const demoRecordings = [
  { id: 930, name: '2026-09-17_09-25-00.mp4', startedAt: demoNow - 5 * 60000, endedAt: null, sizeBytes: 48234496, playable: false, thumbnailUrl: null, mediaUrl: null },
  { id: 929, name: '2026-09-17_09-20-00.mp4', startedAt: demoNow - 10 * 60000, endedAt: demoNow - 5 * 60000, sizeBytes: 79364096, playable: true, thumbnailUrl: demoImage('09:20 segment', '#006874'), mediaUrl: null },
  { id: 928, name: '2026-09-17_09-15-00.mp4', startedAt: demoNow - 15 * 60000, endedAt: demoNow - 10 * 60000, sizeBytes: 78184448, playable: true, thumbnailUrl: demoImage('09:15 segment', '#00838f'), mediaUrl: null }
];

const demoVideoOptions = [
  { camera: 'back', width: 640, height: 480, fps: 15, encoder: 'OMX.qcom.video.encoder.avc' },
  { camera: 'back', width: 1280, height: 720, fps: 15, encoder: 'OMX.qcom.video.encoder.avc' },
  { camera: 'front', width: 640, height: 480, fps: 15, encoder: 'OMX.qcom.video.encoder.avc' }
];

let demoVideoConfig = { camera: 'back', width: 640, height: 480, fps: 15, encoder: 'OMX.qcom.video.encoder.avc' };

function demoDateFilter(path, rows) {
  const q = new URL(path, location.origin).searchParams;
  const from = Number(q.get('from'));
  const to = Number(q.get('to'));
  return from && to ? rows.filter(row => row.startedAt >= from && row.startedAt < to) : rows;
}

async function demoApi(path, options = {}) {
  await new Promise(r => setTimeout(r, 100));
  if (path.startsWith('/api/status')) return {
    ip: '192.0.2.1',
    uptimeSeconds: 384266,
    cpuPercent: 18.5,
    memoryAvailableKb: 612448,
    memoryTotalKb: 1998848,
    storageFreeBytes: 4867483648,
    storageTotalBytes: 13743895347,
    batteryPercent: 82,
    batteryTemperatureC: 29.4,
    wifiRssi: -45,
    pipeline: 'camera=back video=640x480@15 encoder=OMX.qcom.video.encoder.avc file=2026-09-17_09-25-00.mp4 motion=2.14% eventState=IDLE',
    thermal: [{ type: 'CPU', celsius: 38.2 }, { type: 'Battery', celsius: 29.4 }]
  };
  if (path.startsWith('/api/events')) return demoDateFilter(path, demoEvents);
  if (path.startsWith('/api/recordings')) return demoDateFilter(path, demoRecordings);
  if (path.startsWith('/api/media-range')) return { count: 128, oldestAt: demoNow - 86400000, newestAt: demoNow };
  if (path.startsWith('/api/video-config')) {
    if (options.method === 'POST') demoVideoConfig = JSON.parse(options.body);
    return { active: demoVideoConfig, options: demoVideoOptions };
  }
  if (path.startsWith('/api/masks')) {
    return options.method === 'POST' ? JSON.parse(options.body) : [{ left: 0.1, top: 0.15, right: 0.35, bottom: 0.45 }];
  }
  if (path.startsWith('/api/motion-settings')) {
    return options.method === 'POST' ? JSON.parse(options.body) : { pixelDelta: 20, scorePercent: 2.5, verifyMs: 750, quietMs: 10000 };
  }
  throw Error('No demo response for ' + path);
}

// Toast notification
let snackbarTimer = null;
function toast(message, kind = 'info') {
  const snackbar = $('#snackbar');
  if (!snackbar) return;
  const icon = snackbar.querySelector('md-icon');
  const label = snackbar.querySelector('.m3-snackbar-label');
  const icons = { success: 'check_circle', error: 'error', info: 'info' };
  icon.textContent = icons[kind] || icons.info;
  label.textContent = message;
  snackbar.dataset.kind = kind;
  snackbar.classList.add('show');
  clearTimeout(snackbarTimer);
  snackbarTimer = setTimeout(() => snackbar.classList.remove('show'), 4000);
}

// API helper
async function api(path, options = {}) {
  if (DEMO) return demoApi(path, options);
  const res = await fetch(path, options);
  if (!res.ok) throw new Error(`HTTP ${res.status}`);
  return res.json();
}

// Theme handling
function initTheme() {
  const saved = localStorage.getItem('nexus-hawk-theme');
  const prefersDark = window.matchMedia('(prefers-color-scheme: dark)').matches;
  const isDark = saved === 'dark' || (!saved && prefersDark);
  setTheme(isDark ? 'dark' : 'light');

  $$('#theme-toggle, #compact-theme-toggle').forEach(themeBtn => {
    themeBtn.onclick = () => {
      const current = document.documentElement.getAttribute('data-theme') || (prefersDark ? 'dark' : 'light');
      const next = current === 'dark' ? 'light' : 'dark';
      setTheme(next);
      localStorage.setItem('nexus-hawk-theme', next);
    };
  });
}

function setTheme(theme) {
  document.documentElement.setAttribute('data-theme', theme);
  $$('#theme-icon, #compact-theme-icon').forEach(icon => {
    icon.textContent = theme === 'dark' ? 'light_mode' : 'dark_mode';
  });
}

// Adaptive primary navigation: rail on larger screens, bottom bar on compact screens.
function initNavigation() {
  const destinations = $$('.m3-nav-destination');
  const pages = $$('.m3-page');
  const activate = (activeIndex, updateHistory = false) => {
    if (!Number.isInteger(activeIndex) || activeIndex < 0 || activeIndex >= pages.length) activeIndex = 0;
    pages.forEach((page, idx) => {
      page.classList.toggle('active', idx === activeIndex);
      page.setAttribute('aria-hidden', idx === activeIndex ? 'false' : 'true');
    });
    destinations.forEach(destination => {
      const isActive = Number(destination.dataset.page) === activeIndex;
      destination.classList.toggle('active', isActive);
      if (isActive) destination.setAttribute('aria-current', 'page');
      else destination.removeAttribute('aria-current');
    });
    const route = PAGE_ROUTES[activeIndex];
    if (updateHistory && location.hash !== `#${route}`) history.pushState({ page: route }, '', `#${route}`);
    document.title = `${PAGE_TITLES[activeIndex]} · Nexus Hawk`;
    const reduceMotion = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
    window.scrollTo({ top: 0, behavior: reduceMotion ? 'auto' : 'smooth' });
    onTabActivated(activeIndex);
  };

  destinations.forEach(destination => {
    destination.addEventListener('click', () => activate(Number(destination.dataset.page), true));
  });

  const activateFromLocation = () => {
    const route = location.hash.slice(1).toLowerCase();
    activate(Math.max(0, PAGE_ROUTES.indexOf(route)));
  };
  window.addEventListener('popstate', activateFromLocation);
  activateFromLocation();
}

async function onTabActivated(index) {
  if (index === 1) await loadEvents();
  if (index === 2) await loadRecordings();
  if (index === 3 && !videoConfigOptions.length) await loadVideoConfig();
  if (index === 4) {
    await loadMasks();
    await loadMotionSettings();
    if (!livePeer) startLive();
  }
}

// Status & Dashboard
async function refreshStatus() {
  try {
    latestStatus = await api('/api/status');
    $$('#status-badge, #compact-status-badge').forEach(badge => {
      badge.textContent = DEMO ? 'Demo' : 'Online';
      badge.className = 'm3-status-badge online';
    });

    $('#service-status').textContent = (DEMO ? 'Simulated Device' : 'Service Online') + ' · ' + (latestStatus.ip || 'LAN IP Unavailable');

    const p = latestStatus.pipeline || '';
    const camera = p.match(/camera=(\w+)/);
    const video = p.match(/video=([^ ]+)/);
    const encoder = p.match(/encoder=([^ ]+)/);
    const file = p.match(/file=([^ ]+)/);
    $('#pipeline-status').textContent = [
      camera && `Cam: ${camera[1]}`,
      video && video[1],
      encoder && encoder[1],
      file && `File: ${file[1]}`
    ].filter(Boolean).join(' · ') || 'Waiting for camera';

    const motionMatch = p.match(/motion=([\d.]+)%.*eventState=(\w+)/);
    $('#motion-status').textContent = motionMatch ? `Score: ${motionMatch[1]}% · State: ${motionMatch[2]}` : 'Monitoring active';

    $('#device-status').textContent = `Battery: ${latestStatus.batteryPercent}% (${latestStatus.batteryTemperatureC}°C) · Storage: ${size(latestStatus.storageFreeBytes)} free · RSSI: ${latestStatus.wifiRssi} dBm`;

    renderSystemDetails();
  } catch (err) {
    $$('#status-badge, #compact-status-badge').forEach(badge => {
      badge.textContent = 'Offline';
      badge.className = 'm3-status-badge offline';
    });
  }
}

function renderSystemDetails() {
  const container = $('#system-data-grid');
  if (!container || !latestStatus.ip) return;
  const items = [
    ['IP Address', latestStatus.ip],
    ['Uptime', `${Math.floor((latestStatus.uptimeSeconds || 0) / 60)} minutes`],
    ['CPU Usage', `${latestStatus.cpuPercent}%`],
    ['RAM Free / Total', `${size((latestStatus.memoryAvailableKb || 0) * 1024)} / ${size((latestStatus.memoryTotalKb || 0) * 1024)}`],
    ['Storage Free / Total', `${size(latestStatus.storageFreeBytes)} / ${size(latestStatus.storageTotalBytes)}`],
    ['Battery Level & Temp', `${latestStatus.batteryPercent}% · ${latestStatus.batteryTemperatureC} °C`],
    ['Wi-Fi Signal (RSSI)', `${latestStatus.wifiRssi} dBm`],
    ['Pipeline Diagnostic', latestStatus.pipeline]
  ];
  (latestStatus.thermal || []).forEach(t => {
    items.push([`Thermal [${t.type}]`, `${t.celsius} °C`]);
  });

  container.innerHTML = items.map(([k, v]) => `
    <div class="m3-data-item">
      <dt>${safe(String(k))}</dt>
      <dd>${safe(String(v ?? '—'))}</dd>
    </div>
  `).join('');
}

// Events tab
async function loadEvents(more = false) {
  const list = $('#event-list');
  const dateVal = $('#event-date').value;
  $('#more-events').disabled = true;
  list.setAttribute('aria-busy', 'true');

  try {
    const p = new URLSearchParams();
    if (dateVal) {
      const from = new Date(dateVal + 'T00:00:00');
      const to = new Date(from);
      to.setDate(to.getDate() + 1);
      p.set('from', from.getTime());
      p.set('to', to.getTime());
    }
    p.set('limit', PAGE_SIZE);
    p.set('offset', more ? eventRows.length : 0);

    const rows = await api('/api/events?' + p);
    eventRows = more ? eventRows.concat(rows) : rows;

    if (!eventRows.length) {
      list.innerHTML = `<div class="m3-empty-state">No motion events detected${dateVal ? ' on this date' : ''}.</div>`;
    } else {
      list.innerHTML = eventRows.map(e => `
        <article class="m3-event-card">
          ${e.snapshotUrl ? `<img class="m3-event-thumb" loading="lazy" src="${e.snapshotUrl}" alt="Event ${e.id}">` : `<div class="m3-event-thumb m3-media-placeholder"><md-icon>photo_camera</md-icon></div>`}
          <div class="m3-event-info">
            <div class="m3-event-title">
              <span>Event #${e.id}</span>
              <span class="m3-status-label ${e.state}">${safe(e.state)}</span>
            </div>
            <div class="m3-event-meta">
              ${fmt(e.startedAt)} → ${fmt(e.endedAt)}<br>
              Peak Motion Score: <strong>${e.score.toFixed(2)}%</strong>
            </div>
          </div>
        </article>
      `).join('');
    }

    $('#more-events').hidden = rows.length < PAGE_SIZE;
  } catch (err) {
    list.innerHTML = '<div class="m3-empty-state">Could not load events. Please try again.</div>';
    toast('Error loading events', 'error');
  } finally {
    $('#more-events').disabled = false;
    list.setAttribute('aria-busy', 'false');
  }
}

// Recordings tab
async function loadRecordings(more = false) {
  const grid = $('#recording-grid');
  const dateVal = $('#recording-date').value;
  $('#more-recordings').disabled = true;
  grid.setAttribute('aria-busy', 'true');

  try {
    const p = new URLSearchParams();
    if (dateVal) {
      const from = new Date(dateVal + 'T00:00:00');
      const to = new Date(from);
      to.setDate(to.getDate() + 1);
      p.set('from', from.getTime());
      p.set('to', to.getTime());
    }
    p.set('limit', PAGE_SIZE);
    p.set('offset', more ? recordingRows.length : 0);

    const [rows, range] = await Promise.all([
      api('/api/recordings?' + p),
      api('/api/media-range')
    ]);

    // A segment still being written cannot be opened safely. Keep it out of
    // the archive grid instead of presenting a disabled, empty media tile.
    const playableRows = rows.filter(recording => recording.playable);
    recordingRows = more ? recordingRows.concat(playableRows) : playableRows;

    $('#recording-range').textContent = range.count ?
      `Stored range: ${fmt(range.oldestAt)} → ${fmt(range.newestAt)} · ${range.count} segments total` :
      'No recordings stored on disk';

    if (!recordingRows.length) {
      grid.innerHTML = `<div class="m3-empty-state m3-grid-empty">No recordings found${dateVal ? ' on this date' : ''}.</div>`;
    } else {
      grid.innerHTML = recordingRows.map(r => {
        const stateText = !r.endedAt ? 'Recording now' : (r.playable ? 'Ready to play' : 'Interrupted');
        return `
          <button type="button" class="m3-recording-tile" data-id="${r.id}" ${r.playable ? '' : 'disabled'}>
            <div class="m3-recording-thumb-wrapper">
              ${r.thumbnailUrl ? `<img loading="lazy" src="${r.thumbnailUrl}" alt="${safe(r.name)}">` : `<md-icon class="m3-placeholder-icon">videocam</md-icon>`}
              ${r.playable ? `<div class="play-badge"><md-icon>play_arrow</md-icon></div>` : ''}
            </div>
            <div class="m3-recording-info">
              <span class="m3-recording-name" title="${safe(r.name)}">${safe(r.name)}</span>
              <span class="m3-recording-meta">${fmt(r.startedAt)} · ${size(r.sizeBytes)}</span>
              <span class="m3-status-label ${r.playable ? 'active' : ''}">${stateText}</span>
            </div>
          </button>
        `;
      }).join('');

      $$('.m3-recording-tile[data-id]').forEach(tile => {
        tile.onclick = () => {
          const item = recordingRows.find(x => String(x.id) === tile.dataset.id);
          if (item && item.playable) openPlayer(item);
        };
      });
    }

    $('#more-recordings').hidden = rows.length < PAGE_SIZE;
  } catch (err) {
    grid.innerHTML = '<div class="m3-empty-state m3-grid-empty">Could not load recordings.</div>';
    toast('Error loading recordings', 'error');
  } finally {
    $('#more-recordings').disabled = false;
    grid.setAttribute('aria-busy', 'false');
  }
}

// Player Dialog
function openPlayer(r) {
  const dialog = $('#player-dialog');
  const video = $('#dialog-video');
  $('#player-title').textContent = r.name;
  $('#player-meta').textContent = `${fmt(r.startedAt)} → ${fmt(r.endedAt)} · ${size(r.sizeBytes)}`;

  if (DEMO) {
    video.poster = r.thumbnailUrl || demoImage('Recording preview', '#006874');
  } else {
    video.src = r.mediaUrl;
    video.play().catch(() => {});
  }
  dialog.showModal();
}

function closePlayer() {
  const dialog = $('#player-dialog');
  if (dialog.open) dialog.close();
}

function resetPlayer() {
  const video = $('#dialog-video');
  video.pause();
  video.removeAttribute('src');
  video.load();
}

// Video Configuration
async function loadVideoConfig() {
  try {
    const data = await api('/api/video-config');
    videoConfigOptions = data.options;
    renderVideoConfig(data.active);
  } catch (err) {
    toast('Could not load camera configurations', 'error');
  }
}

function renderVideoConfig(active) {
  const setOptions = (select, values, selected, label = value => value) => {
    select.innerHTML = values.map(value => {
      const selectedAttribute = value === selected ? ' selected' : '';
      return `<md-select-option value="${safe(value)}"${selectedAttribute}><div slot="headline">${safe(label(value))}</div></md-select-option>`;
    }).join('');
    // Material Web upgrades dynamically inserted options asynchronously. The
    // selected attribute provides the initial value; this second assignment
    // keeps the field label in sync once the child options have upgraded.
    const synchronize = () => { select.value = selected; };
    if (select.updateComplete) select.updateComplete.then(synchronize);
    else requestAnimationFrame(synchronize);
  };

  const camera = $('#config-camera');
  if (active) camera.value = active.camera;

  const currentCam = camera.value || 'back';
  let rows = videoConfigOptions.filter(o => o.camera === currentCam);

  const resolution = $('#config-resolution');
  const uniqueSizes = [...new Set(rows.map(o => `${o.width}x${o.height}`))];
  const wantedRes = active ? `${active.width}x${active.height}` : (uniqueSizes.includes(resolution.value) ? resolution.value : uniqueSizes[0]);
  setOptions(resolution, uniqueSizes, wantedRes);

  rows = rows.filter(o => `${o.width}x${o.height}` === wantedRes);
  const fps = $('#config-fps');
  const uniqueFps = [...new Set(rows.map(o => String(o.fps)))];
  const wantedFps = active ? String(active.fps) : (uniqueFps.includes(fps.value) ? fps.value : uniqueFps[0]);
  setOptions(fps, uniqueFps, wantedFps, value => `${value} fps`);

  rows = rows.filter(o => String(o.fps) === wantedFps);
  const encoder = $('#config-encoder');
  const uniqueEncoders = [...new Set(rows.map(o => o.encoder))];
  const wantedEncoder = active ? active.encoder : (uniqueEncoders.includes(encoder.value) ? encoder.value : uniqueEncoders[0]);
  setOptions(encoder, uniqueEncoders, wantedEncoder);
}

// Motion Mask Editor
const canvas = $('#mask-canvas');
const ctx = canvas ? canvas.getContext('2d') : null;

function drawMasks() {
  if (!ctx || !canvas) return;
  ctx.clearRect(0, 0, canvas.width, canvas.height);
  masks.forEach((m, i) => {
    const x = m.left * canvas.width;
    const y = m.top * canvas.height;
    const w = (m.right - m.left) * canvas.width;
    const h = (m.bottom - m.top) * canvas.height;

    const isSel = i === selectedMaskIndex;
    ctx.fillStyle = isSel ? 'rgba(79, 216, 235, 0.42)' : 'rgba(0, 104, 116, 0.45)';
    ctx.fillRect(x, y, w, h);

    ctx.strokeStyle = isSel ? '#4fd8eb' : '#ffffff';
    ctx.lineWidth = isSel ? 3 : 2;
    ctx.strokeRect(x, y, w, h);

    if (isSel) {
      ctx.fillStyle = '#4fd8eb';
      ctx.fillRect(x + w - 12, y + h - 12, 24, 24);
    }
  });

  const delBtn = $('#delete-mask-btn');
  if (delBtn) delBtn.disabled = selectedMaskIndex < 0;
  canvas.setAttribute('aria-label', selectedMaskIndex < 0
    ? `Motion exclusion mask editor, ${masks.length} areas. Click an area to select it.`
    : `Motion exclusion mask editor, area ${selectedMaskIndex + 1} of ${masks.length} selected.`);
}

function getPoint(e) {
  const r = canvas.getBoundingClientRect();
  return {
    x: (e.clientX - r.left) / r.width,
    y: (e.clientY - r.top) / r.height
  };
}

function initMaskCanvas() {
  if (!canvas) return;
  canvas.onpointerdown = e => {
    const p = getPoint(e);
    selectedMaskIndex = -1;
    for (let i = masks.length - 1; i >= 0; i--) {
      const m = masks[i];
      if (p.x >= m.left && p.x <= m.right && p.y >= m.top && p.y <= m.bottom) {
        selectedMaskIndex = i;
        const isResize = Math.abs(p.x - m.right) < 0.05 && Math.abs(p.y - m.bottom) < 0.05;
        dragInfo = {
          mode: isResize ? 'resize' : 'move',
          x: p.x,
          y: p.y,
          start: { ...m }
        };
        canvas.setPointerCapture(e.pointerId);
        break;
      }
    }
    drawMasks();
  };

  canvas.onpointermove = e => {
    if (!dragInfo || selectedMaskIndex < 0) return;
    const p = getPoint(e);
    const m = masks[selectedMaskIndex];
    const dx = p.x - dragInfo.x;
    const dy = p.y - dragInfo.y;

    if (dragInfo.mode === 'move') {
      const w = dragInfo.start.right - dragInfo.start.left;
      const h = dragInfo.start.bottom - dragInfo.start.top;
      m.left = Math.max(0, Math.min(1 - w, dragInfo.start.left + dx));
      m.top = Math.max(0, Math.min(1 - h, dragInfo.start.top + dy));
      m.right = m.left + w;
      m.bottom = m.top + h;
    } else {
      m.right = Math.max(m.left + 0.04, Math.min(1, dragInfo.start.right + dx));
      m.bottom = Math.max(m.top + 0.04, Math.min(1, dragInfo.start.bottom + dy));
    }
    drawMasks();
  };

  canvas.onpointerup = () => { dragInfo = null; };

  canvas.onkeydown = event => {
    if (selectedMaskIndex < 0) return;
    if (event.key === 'Delete' || event.key === 'Backspace') {
      event.preventDefault();
      masks.splice(selectedMaskIndex, 1);
      selectedMaskIndex = -1;
      drawMasks();
      toast('Mask area deleted');
      return;
    }

    const movement = {
      ArrowLeft: [-1, 0],
      ArrowRight: [1, 0],
      ArrowUp: [0, -1],
      ArrowDown: [0, 1]
    }[event.key];
    if (!movement) return;
    event.preventDefault();
    const step = event.shiftKey ? 0.05 : 0.01;
    const mask = masks[selectedMaskIndex];
    const width = mask.right - mask.left;
    const height = mask.bottom - mask.top;
    mask.left = Math.max(0, Math.min(1 - width, mask.left + movement[0] * step));
    mask.top = Math.max(0, Math.min(1 - height, mask.top + movement[1] * step));
    mask.right = mask.left + width;
    mask.bottom = mask.top + height;
    drawMasks();
  };

  $('#add-mask-btn').onclick = () => {
    masks.push({ left: 0.3, top: 0.3, right: 0.7, bottom: 0.7 });
    selectedMaskIndex = masks.length - 1;
    drawMasks();
    toast('Mask area added');
  };

  $('#delete-mask-btn').onclick = () => {
    if (selectedMaskIndex >= 0) {
      masks.splice(selectedMaskIndex, 1);
      selectedMaskIndex = -1;
      drawMasks();
      toast('Mask area deleted');
    }
  };

  $('#save-masks-btn').onclick = async () => {
    try {
      masks = await api('/api/masks', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(masks)
      });
      selectedMaskIndex = -1;
      drawMasks();
      toast('Motion masks saved to device', 'success');
    } catch (err) {
      toast('Failed to save masks', 'error');
    }
  };
}

async function loadMasks() {
  try {
    masks = await api('/api/masks');
    selectedMaskIndex = -1;
    drawMasks();
  } catch (err) {
    toast('Error loading masks', 'error');
  }
}

// Motion Settings
async function loadMotionSettings() {
  try {
    const s = await api('/api/motion-settings');
    $('#motion-pixel-delta').value = String(s.pixelDelta);
    $('#motion-score').value = String(s.scorePercent);
    $('#motion-verify').value = String(s.verifyMs);
    $('#motion-quiet').value = String(s.quietMs);
  } catch (err) {
    toast('Error loading motion settings', 'error');
  }
}

async function saveMotionSettings() {
  const btn = $('#save-motion-settings-btn');
  const fields = [
    $('#motion-pixel-delta'),
    $('#motion-score'),
    $('#motion-verify'),
    $('#motion-quiet')
  ];
  if (fields.some(field => !field.checkValidity())) {
    fields.forEach(field => field.reportValidity());
    toast('Invalid values, please check and retry', 'error');
    return;
  }
  btn.disabled = true;
  btn.setAttribute('aria-busy', 'true');
  try {
    const payload = {
      pixelDelta: Number($('#motion-pixel-delta').value),
      scorePercent: Number($('#motion-score').value),
      verifyMs: Number($('#motion-verify').value),
      quietMs: Number($('#motion-quiet').value)
    };
    await api('/api/motion-settings', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload)
    });
    toast('Motion parameters saved', 'success');
  } catch (err) {
    toast('Invalid values, please check and retry', 'error');
  } finally {
    btn.disabled = false;
    btn.removeAttribute('aria-busy');
  }
}

// WebRTC Live Stream
async function waitIce(pc) {
  if (pc.iceGatheringState === 'complete') return;
  await new Promise((resolve, reject) => {
    const timeout = setTimeout(() => reject(new Error('ICE gathering timeout')), 5000);
    pc.onicegatheringstatechange = () => {
      if (pc.iceGatheringState === 'complete') {
        clearTimeout(timeout);
        resolve();
      }
    };
  });
}

async function startLive() {
  stopLive();
  const statusEl = $('#live-status');

  if (DEMO) {
    $('#live-video').poster = demoImage('Live Camera · Back (Demo)', '#006874');
    $('#mask-video').poster = demoImage('Motion Mask Canvas (Demo)', '#00838f');
    statusEl.textContent = 'WebRTC connected · H.264 · 15 fps (Simulated)';
    return;
  }

  try {
    statusEl.textContent = 'Negotiating WebRTC stream…';
    const pc = new RTCPeerConnection({ iceServers: [] });
    livePeer = pc;

    const transceiver = pc.addTransceiver('video', { direction: 'recvonly' });
    const caps = RTCRtpReceiver.getCapabilities && RTCRtpReceiver.getCapabilities('video');
    if (caps && transceiver.setCodecPreferences) {
      const h264 = caps.codecs.filter(c => c.mimeType.toLowerCase() === 'video/h264');
      const other = caps.codecs.filter(c => c.mimeType.toLowerCase() !== 'video/h264');
      transceiver.setCodecPreferences([...h264, ...other]);
    }

    pc.ontrack = e => {
      const stream = e.streams[0] || new MediaStream([e.track]);
      $('#live-video').srcObject = stream;
      $('#mask-video').srcObject = stream;
    };

    pc.onconnectionstatechange = () => {
      statusEl.textContent = 'WebRTC: ' + pc.connectionState;
      if (['failed', 'closed', 'disconnected'].includes(pc.connectionState)) {
        clearInterval(statsTimer);
      }
    };

    await pc.setLocalDescription(await pc.createOffer());
    await waitIce(pc);

    const res = await fetch('/api/webrtc/offer', {
      method: 'POST',
      headers: { 'Content-Type': 'application/sdp' },
      body: pc.localDescription.sdp
    });

    if (!res.ok) throw new Error(await res.text());
    const answerSdp = await res.text();
    await pc.setRemoteDescription({ type: 'answer', sdp: answerSdp });

    statsTimer = setInterval(async () => {
      if (!livePeer) return;
      const stats = await pc.getStats();
      for (const report of stats.values()) {
        if (report.type === 'inbound-rtp' && report.kind === 'video') {
          const codec = stats.get(report.codecId);
          statusEl.textContent = `Live: ${pc.connectionState} · ${(codec && codec.mimeType) || 'H.264'} · ${report.framesPerSecond || 0} fps (${report.framesDecoded || 0} decoded)`;
        }
      }
    }, 2000);
  } catch (err) {
    // A proxy or web server can return an entire HTML error page here. Keep the
    // live-region message short and useful instead of exposing transport markup.
    statusEl.textContent = 'Live stream unavailable. Check that the device is online.';
    stopLive(false);
  }
}

function stopLive(update = true) {
  clearInterval(statsTimer);
  statsTimer = null;
  if (livePeer) {
    livePeer.close();
    livePeer = null;
  }
  $('#live-video').srcObject = null;
  $('#mask-video').srcObject = null;
  if (update) $('#live-status').textContent = 'Stream stopped';
  drawMasks();
}

// Material 3 single-date picker. Material Web has no stable date-picker
// element, so this local implementation uses the native dialog focus model.
const datePicker = {
  active: null,
  draft: null,
  viewYear: new Date().getFullYear(),
  viewMonth: new Date().getMonth(),
  mode: 'calendar',
  yearStart: new Date().getFullYear() - 5,
  opener: null,
  inputValid: true
};

const pad2 = n => String(n).padStart(2, '0');
const dateToIso = date => `${date.getFullYear()}-${pad2(date.getMonth() + 1)}-${pad2(date.getDate())}`;
const sameDate = (a, b) => a && b && dateToIso(a) === dateToIso(b);

function parsePickerDate(value) {
  if (!value) return null;
  const parts = value.includes('-') ? value.split('-').map(Number) : value.split('/').map(Number);
  const [year, month, day] = value.includes('-') ? parts : [parts[2], parts[0], parts[1]];
  if (!year || !month || !day || month < 1 || month > 12 || day < 1 || day > 31) return null;
  const date = new Date(year, month - 1, day);
  return date.getFullYear() === year && date.getMonth() === month - 1 && date.getDate() === day ? date : null;
}

function formatPickerDate(date, options = { year: 'numeric', month: 'short', day: 'numeric' }) {
  return date ? new Intl.DateTimeFormat(undefined, options).format(date) : 'No date selected';
}

function shiftPickerMonth(date, delta) {
  const target = new Date(date.getFullYear(), date.getMonth() + delta, 1);
  const lastDay = new Date(target.getFullYear(), target.getMonth() + 1, 0).getDate();
  return new Date(target.getFullYear(), target.getMonth(), Math.min(date.getDate(), lastDay));
}

function updateDateTrigger(name) {
  const input = $(`#${name}-date`);
  const trigger = $(`#${name}-date-trigger`);
  trigger.querySelector('.m3-date-picker-trigger-value').textContent =
    formatPickerDate(parsePickerDate(input.value)) === 'No date selected'
      ? 'Select date'
      : formatPickerDate(parsePickerDate(input.value));
}

function setDatePickerMode(mode) {
  datePicker.mode = mode;
  const calendar = $('#date-picker-calendar');
  const inputMode = $('#date-picker-input-mode');
  const years = $('#date-picker-years');
  calendar.hidden = mode !== 'calendar';
  inputMode.hidden = mode !== 'input';
  years.hidden = mode !== 'years';
  $('#date-picker-previous').hidden = mode === 'input';
  $('#date-picker-next').hidden = mode === 'input';
  $('#date-picker-month-title').hidden = mode === 'input';
  const modeButton = $('#date-picker-mode');
  modeButton.hidden = mode === 'years';
  modeButton.setAttribute('aria-label', mode === 'input' ? 'Switch to calendar view' : 'Switch to text input');
  modeButton.querySelector('md-icon').textContent = mode === 'input' ? 'calendar_month' : 'edit';
}

function renderDatePicker(focusIso = null) {
  const dialog = $('#date-picker-dialog');
  const title = datePicker.active === 'event' ? 'Select event date' : 'Select recording date';
  $('#date-picker-title').textContent = title;
  $('#date-picker-headline').textContent = formatPickerDate(datePicker.draft);
  $('#date-picker-calendar').setAttribute('aria-label', `${title}, ${formatPickerDate(new Date(datePicker.viewYear, datePicker.viewMonth, 1), { year: 'numeric', month: 'long' })}`);
  $('#date-picker-month-title').textContent = formatPickerDate(new Date(datePicker.viewYear, datePicker.viewMonth, 1), { year: 'numeric', month: 'long' });

  setDatePickerMode(datePicker.mode);
  if (datePicker.mode === 'calendar') renderCalendar(focusIso);
  if (datePicker.mode === 'years') renderYearPicker();
  if (datePicker.mode === 'input') {
    const input = $('#date-picker-text-input');
    input.value = datePicker.draft ? dateToIso(datePicker.draft) : '';
    datePicker.inputValid = true;
    $('#date-picker-input-error').hidden = true;
    queueMicrotask(() => input.focus());
  }
  dialog.querySelector('#date-picker-confirm').disabled = !datePicker.inputValid;
}

function renderCalendar(focusIso = null) {
  const grid = $('#date-picker-calendar');
  const weekday = new Intl.DateTimeFormat(undefined, { weekday: 'short' });
  const weekdays = Array.from({ length: 7 }, (_, i) => weekday.format(new Date(2023, 0, i + 1)));
  const first = new Date(datePicker.viewYear, datePicker.viewMonth, 1);
  const lastDay = new Date(datePicker.viewYear, datePicker.viewMonth + 1, 0).getDate();
  const today = new Date();
  const prefix = Array.from({ length: first.getDay() }, () => '<div class="m3-date-picker-day-cell" role="gridcell" aria-hidden="true"></div>').join('');
  const days = Array.from({ length: lastDay }, (_, index) => {
    const date = new Date(datePicker.viewYear, datePicker.viewMonth, index + 1);
    const iso = dateToIso(date);
    const classes = [
      'm3-date-picker-day',
      sameDate(date, datePicker.draft) && 'm3-date-picker-day--selected',
      sameDate(date, today) && 'm3-date-picker-day--today'
    ].filter(Boolean).join(' ');
    return `<div class="m3-date-picker-day-cell" role="gridcell"><button class="${classes}" type="button" data-date="${iso}" aria-label="${formatPickerDate(date, { weekday: 'long', year: 'numeric', month: 'long', day: 'numeric' })}" aria-pressed="${sameDate(date, datePicker.draft)}">${index + 1}</button></div>`;
  }).join('');
  grid.innerHTML = weekdays.map(day => `<div class="m3-date-picker-weekday" role="columnheader">${day}</div>`).join('') + prefix + days;
  if (focusIso) queueMicrotask(() => grid.querySelector(`[data-date="${focusIso}"]`)?.focus());
}

function renderYearPicker() {
  const years = $('#date-picker-years');
  $('#date-picker-month-title').textContent = `${datePicker.yearStart}–${datePicker.yearStart + 11}`;
  years.innerHTML = Array.from({ length: 12 }, (_, index) => {
    const year = datePicker.yearStart + index;
    const selected = year === datePicker.viewYear;
    return `<button class="m3-date-picker-year ${selected ? 'm3-date-picker-year--selected' : ''}" type="button" role="gridcell" data-year="${year}" aria-pressed="${selected}">${year}</button>`;
  }).join('');
}

function openDatePicker(name) {
  const input = $(`#${name}-date`);
  const selected = parsePickerDate(input.value);
  const base = selected || new Date();
  datePicker.active = name;
  datePicker.draft = selected;
  datePicker.viewYear = base.getFullYear();
  datePicker.viewMonth = base.getMonth();
  datePicker.yearStart = base.getFullYear() - 5;
  datePicker.mode = 'calendar';
  datePicker.opener = $(`#${name}-date-trigger`);
  datePicker.opener.setAttribute('aria-expanded', 'true');
  renderDatePicker();
  $('#date-picker-dialog').showModal();
  queueMicrotask(() => $('#date-picker-calendar').querySelector('.m3-date-picker-day--selected, .m3-date-picker-day--today, .m3-date-picker-day')?.focus());
}

function applyPickerDate() {
  const input = $(`#${datePicker.active}-date`);
  input.value = datePicker.draft ? dateToIso(datePicker.draft) : '';
  updateDateTrigger(datePicker.active);
  input.dispatchEvent(new Event('change', { bubbles: true }));
  $('#date-picker-dialog').close();
}

function clearPickerDate(name) {
  const input = $(`#${name}-date`);
  input.value = '';
  updateDateTrigger(name);
  input.dispatchEvent(new Event('change', { bubbles: true }));
}

function initDatePicker() {
  ['event', 'recording'].forEach(name => {
    updateDateTrigger(name);
    $(`#${name}-date-trigger`).onclick = () => openDatePicker(name);
  });

  $('#date-picker-mode').onclick = () => {
    datePicker.mode = datePicker.mode === 'input' ? 'calendar' : 'input';
    renderDatePicker();
  };
  $('#date-picker-month-title').onclick = () => {
    datePicker.mode = 'years';
    renderDatePicker();
  };
  $('#date-picker-previous').onclick = () => {
    if (datePicker.mode === 'years') datePicker.yearStart -= 12;
    else {
      const view = new Date(datePicker.viewYear, datePicker.viewMonth - 1, 1);
      datePicker.viewYear = view.getFullYear();
      datePicker.viewMonth = view.getMonth();
    }
    renderDatePicker();
  };
  $('#date-picker-next').onclick = () => {
    if (datePicker.mode === 'years') datePicker.yearStart += 12;
    else {
      const view = new Date(datePicker.viewYear, datePicker.viewMonth + 1, 1);
      datePicker.viewYear = view.getFullYear();
      datePicker.viewMonth = view.getMonth();
    }
    renderDatePicker();
  };
  $('#date-picker-calendar').onclick = event => {
    const day = event.target.closest('[data-date]');
    if (!day) return;
    datePicker.draft = parsePickerDate(day.dataset.date);
    renderDatePicker(day.dataset.date);
  };
  $('#date-picker-calendar').onkeydown = event => {
    const day = event.target.closest('[data-date]');
    if (!day) return;
    const current = parsePickerDate(day.dataset.date);
    const offsets = { ArrowLeft: -1, ArrowRight: 1, ArrowUp: -7, ArrowDown: 7 };
    if (Object.prototype.hasOwnProperty.call(offsets, event.key)) {
      event.preventDefault();
      const next = new Date(current);
      next.setDate(next.getDate() + offsets[event.key]);
      datePicker.viewYear = next.getFullYear();
      datePicker.viewMonth = next.getMonth();
      datePicker.draft = next;
      renderDatePicker(dateToIso(next));
    } else if (event.key === 'Home' || event.key === 'End') {
      event.preventDefault();
      const next = new Date(current);
      next.setDate(next.getDate() + (event.key === 'Home' ? -current.getDay() : 6 - current.getDay()));
      datePicker.viewYear = next.getFullYear();
      datePicker.viewMonth = next.getMonth();
      datePicker.draft = next;
      renderDatePicker(dateToIso(next));
    } else if (event.key === 'PageUp' || event.key === 'PageDown') {
      event.preventDefault();
      const next = shiftPickerMonth(current, event.key === 'PageUp' ? -1 : 1);
      datePicker.viewYear = next.getFullYear();
      datePicker.viewMonth = next.getMonth();
      datePicker.draft = next;
      renderDatePicker(dateToIso(next));
    }
  };
  $('#date-picker-years').onclick = event => {
    const year = Number(event.target.dataset.year);
    if (!year) return;
    datePicker.viewYear = year;
    datePicker.mode = 'calendar';
    renderDatePicker();
  };
  $('#date-picker-years').onkeydown = event => {
    const yearButton = event.target.closest('[data-year]');
    if (!yearButton) return;
    const offsets = { ArrowLeft: -1, ArrowRight: 1, ArrowUp: -3, ArrowDown: 3 };
    if (!Object.prototype.hasOwnProperty.call(offsets, event.key)) return;
    event.preventDefault();
    const targetYear = Number(yearButton.dataset.year) + offsets[event.key];
    const target = $('#date-picker-years').querySelector(`[data-year="${targetYear}"]`);
    if (target) target.focus();
    else {
      datePicker.yearStart += offsets[event.key] < 0 ? -12 : 12;
      renderDatePicker();
      queueMicrotask(() => $('#date-picker-years').querySelector(`[data-year="${targetYear}"]`)?.focus());
    }
  };
  $('#date-picker-text-input').oninput = event => {
    const error = $('#date-picker-input-error');
    const parsed = parsePickerDate(event.target.value);
    if (event.target.value && !parsed) {
      error.textContent = 'Enter a valid date as YYYY-MM-DD or MM/DD/YYYY.';
      error.hidden = false;
      datePicker.inputValid = false;
      $('#date-picker-confirm').disabled = true;
      return;
    }
    error.hidden = true;
    datePicker.inputValid = true;
    $('#date-picker-confirm').disabled = false;
    datePicker.draft = parsed;
    if (parsed) {
      datePicker.viewYear = parsed.getFullYear();
      datePicker.viewMonth = parsed.getMonth();
    }
    $('#date-picker-headline').textContent = formatPickerDate(parsed);
  };
  $('#date-picker-cancel').onclick = () => $('#date-picker-dialog').close();
  $('#date-picker-confirm').onclick = applyPickerDate;
  $('#date-picker-dialog').addEventListener('close', () => {
    datePicker.opener?.setAttribute('aria-expanded', 'false');
    datePicker.opener?.focus();
    datePicker.active = null;
  });
}

// Initial setup
window.addEventListener('DOMContentLoaded', () => {
  initTheme();
  initNavigation();
  initMaskCanvas();
  initDatePicker();

  // Search & Filters
  $('#event-date').onchange = () => loadEvents();
  $('#clear-event-date').onclick = () => clearPickerDate('event');
  $('#more-events').onclick = () => loadEvents(true);

  $('#recording-date').onchange = () => loadRecordings();
  $('#clear-recording-date').onclick = () => clearPickerDate('recording');
  $('#more-recordings').onclick = () => loadRecordings(true);

  // Player dialog close
  $('#close-player-btn').onclick = closePlayer;
  $('#player-dialog').addEventListener('close', resetPlayer);

  // Video Config
  $('#config-camera').addEventListener('change', () => renderVideoConfig());
  $('#config-resolution').addEventListener('change', () => renderVideoConfig());
  $('#config-fps').addEventListener('change', () => renderVideoConfig());

  $('#apply-video-config-btn').onclick = async () => {
    const btn = $('#apply-video-config-btn');
    btn.disabled = true;
    btn.setAttribute('aria-busy', 'true');
    try {
      stopLive(false);
      const [w, h] = $('#config-resolution').value.split('x').map(Number);
      const payload = {
        camera: $('#config-camera').value,
        width: w,
        height: h,
        fps: Number($('#config-fps').value),
        encoder: $('#config-encoder').value
      };
      const data = await api('/api/video-config', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(payload)
      });
      videoConfigOptions = data.options;
      renderVideoConfig(data.active);
      toast('Video pipeline reconfigured', 'success');
      setTimeout(startLive, 2500);
    } catch (err) {
      toast('Failed to apply configuration', 'error');
      startLive();
    } finally {
      btn.disabled = false;
      btn.removeAttribute('aria-busy');
    }
  };

  // Motion Settings
  $('#save-motion-settings-btn').onclick = saveMotionSettings;

  // Startup runs
  refreshStatus();
  startLive();
  setInterval(refreshStatus, 5000);
});

window.addEventListener('pagehide', () => stopLive(false));
