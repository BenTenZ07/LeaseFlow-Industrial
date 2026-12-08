const API = "http://localhost:8081/api";
const history = {};
const $ = id => document.getElementById(id);

function escapeHTML(value) {
  return String(value).replace(/[&<>"']/g, c => ({
    "&":"&amp;", "<":"&lt;", ">":"&gt;", '"':"&quot;", "'":"&#39;"
  })[c]);
}

function formatTime(seconds) {
  const s = Math.max(0, Number(seconds) || 0);
  return `${String(Math.floor(s/60)).padStart(2,"0")}:${String(s%60).padStart(2,"0")}`;
}

async function get(endpoint) {
  const response = await fetch(`${API}/${endpoint}`);
  if (!response.ok) throw new Error(`API ${endpoint}: ${response.status}`);
  return response.json();
}

async function controlSensor(id, command) {
  const button = $(`control-${id}`);
  if (button) button.disabled = true;

  try {
    const response = await fetch(`${API}/control`, {
      method: "POST",
      headers: { "Content-Type": "text/plain" },
      body: `${command}|${id}`
    });

    if (!response.ok) throw new Error("Control request failed");

    const result = await response.json();
    if (!result.success) throw new Error("Command was rejected");

    await refresh();
  } catch (error) {
    alert(`Could not ${command.toLowerCase()} ${id}: ${error.message}`);
  } finally {
    if (button) button.disabled = false;
  }
}

function drawCharts(sensors) {
  $("charts").innerHTML = sensors.map(s => {
    return `<div class="chart-row">
      <span>${escapeHTML(s.id)}</span>
      <canvas id="chart-${escapeHTML(s.id)}"></canvas>
      <strong>${Number(s.value).toFixed(1)}</strong>
    </div>`;
  }).join("") || '<div class="empty">No telemetry available.</div>';

  sensors.forEach(s => {
    const canvas = $(`chart-${s.id}`);
    if (!canvas) return;

    const ctx = canvas.getContext("2d");
    const width = canvas.clientWidth || 200;
    canvas.width = width * devicePixelRatio;
    canvas.height = 32 * devicePixelRatio;
    ctx.scale(devicePixelRatio, devicePixelRatio);

    const values = history[s.id] || [];
    if (values.length < 2) return;

    const min = Math.min(...values);
    const max = Math.max(...values);

    ctx.strokeStyle = s.status === "ALERT" ? "#ff6d78" : "#42d6a0";
    ctx.lineWidth = 1.7;
    ctx.beginPath();

    values.forEach((v, i) => {
      const x = i * width / (values.length - 1);
      const y = 27 - ((v-min) / (max-min || 1)) * 21;
      i ? ctx.lineTo(x,y) : ctx.moveTo(x,y);
    });

    ctx.stroke();
  });
}

function renderSensors(sensors) {
  $("active").textContent = sensors.length;
  $("alerts").textContent = sensors.filter(s => s.status === "ALERT").length;
  $("network").textContent = "ONLINE";

  $("nodes").innerHTML = sensors.map(s => `
    <div class="sensor-node ${s.status === "ALERT" ? "alert" : ""}">
      <div class="node-icon">${s.type === "TEMPERATURE" ? "♨" : s.type === "PRESSURE" ? "◉" : "〰"}</div>
      <b>${escapeHTML(s.id)}</b>
      <small>${escapeHTML(s.ip)}</small>
      <span class="node-state">${s.paused ? "● PAUSED" : s.status === "ALERT" ? "● ALERT" : "● CONNECTED"}</span>
    </div>
  `).join("") || '<div class="empty">No active sensors.</div>';

  $("sensorRows").innerHTML = sensors.map(s => `
    <tr>
      <td>${escapeHTML(s.id)}</td>
      <td>${escapeHTML(s.type)}</td>
      <td>${escapeHTML(s.ip)}</td>
      <td>${Number(s.value).toFixed(2)}</td>
      <td>
        <span class="status ${s.paused ? "paused" : s.status === "ALERT" ? "alert" : ""}">
          ${s.paused ? "PAUSED" : escapeHTML(s.status)}
        </span>
      </td>
      <td>
        <button
          id="control-${escapeHTML(s.id)}"
          class="control-btn ${s.paused ? "resume-btn" : "pause-btn"}"
          onclick="controlSensor('${escapeHTML(s.id)}','${s.paused ? "RESUME" : "PAUSE"}')">
          ${s.paused ? "RESUME" : "PAUSE"}
        </button>
      </td>
    </tr>
  `).join("") || '<tr><td colspan="6">No active sensors.</td></tr>';

  $("leases").innerHTML = sensors.map(s => {
    const remaining = Number(s.leaseRemaining);
    const percent = Math.max(0, Math.min(100, remaining / 120 * 100));

    return `
      <div class="lease-item">
        <div class="lease-top">
          <b>${escapeHTML(s.id)} ${s.paused ? "(PAUSED)" : ""}</b>
          <span>${formatTime(remaining)}</span>
        </div>
        <div class="bar"><i style="width:${percent}%"></i></div>
      </div>
    `;
  }).join("") || '<div class="empty">No active leases.</div>';

  sensors.forEach(s => {
    history[s.id] ||= [];
    history[s.id].push(Number(s.value));
    if (history[s.id].length > 30) history[s.id].shift();
  });

  drawCharts(sensors);
}

function renderEvents(events) {
  $("events").innerHTML = events.slice(0,25).map(e => `
    <div class="event">
      <i></i>
      <div>
        <b>${escapeHTML(e.type)}</b>
        <small>${escapeHTML(e.message)}</small>
        <time>${new Date(e.time).toLocaleTimeString()}</time>
      </div>
    </div>
  `).join("") || '<div class="empty">No events recorded.</div>';
}

async function refresh() {
  try {
    const [status, sensors, events] = await Promise.all([
      get("status"), get("sensors"), get("events")
    ]);

    $("network").textContent = status.status === "RUNNING" ? "ONLINE" : "OFFLINE";
    renderSensors(sensors);
    renderEvents(events);
  } catch (error) {
    $("network").textContent = "OFFLINE";
    $("network").className = "";
    $("nodes").innerHTML =
      '<div class="empty">Cannot reach the monitoring API. Is the backend running?</div>';
  }
}

function tick() {
  $("clock").textContent = new Date().toLocaleTimeString();
}

tick();
setInterval(tick, 1000);
refresh();
setInterval(refresh, 2000);
