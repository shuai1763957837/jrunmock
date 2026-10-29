(function () {
  "use strict";

  var POLL_MS = 4000;
  var JOB_POLL_MS = 2000;
  var state = {
    activeTab: "mock",
    targets: [],
    selectedPid: null,
    overview: null,
    scripts: [],
    currentScript: "",
    pollTimer: null,
    activeJobId: null,
    activeJob: null,
    jobPollTimer: null,
    remoteSessions: [],
    selectedRemoteSession: null
  };

  var els = {};

  document.addEventListener("DOMContentLoaded", function () {
    bindElements();
    bindEvents();
    refreshAll();
    startPolling();
  });

  function bindElements() {
    [
      "apiState", "refreshAll",
      "tabMock", "tabRemote", "mockTab", "remoteTab",
      "refreshTargets", "targetList",
      "scriptDir", "attachTarget", "reloadTarget", "resetTarget",
      "targetSummary", "ruleList", "newScript",
      "refreshScripts", "scriptList", "scriptDirLabel", "saveScript", "deleteScript",
      "scriptPath", "scriptEditor", "validationBox",
      "remoteHost", "remotePort", "remoteTtl", "remoteMaxHits",
      "executeRemoteMock", "cancelRemoteJob", "remoteJobStatus",
      "remoteScriptPath", "remoteScriptEditor", "remoteValidationBox",
      "refreshRemoteSessions", "remoteSessionList", "remoteSessionDetail",
      "toast"
    ].forEach(function (id) {
      els[id] = document.getElementById(id);
    });
  }

  function bindEvents() {
    els.refreshAll.addEventListener("click", refreshAll);
    els.tabMock.addEventListener("click", function () { switchTab("mock"); });
    els.tabRemote.addEventListener("click", function () { switchTab("remote"); });
    els.refreshTargets.addEventListener("click", refreshTargets);
    els.refreshScripts.addEventListener("click", refreshScripts);
    els.attachTarget.addEventListener("click", attachSelectedTarget);
    els.reloadTarget.addEventListener("click", function () {
      postTargetAction("reload");
    });
    els.resetTarget.addEventListener("click", function () {
      postTargetAction("reset");
    });
    els.newScript.addEventListener("click", createScriptDraft);
    els.saveScript.addEventListener("click", saveScript);
    els.deleteScript.addEventListener("click", deleteScript);
    els.executeRemoteMock.addEventListener("click", executeRemoteMock);
    els.cancelRemoteJob.addEventListener("click", cancelRemoteJob);
    els.refreshRemoteSessions.addEventListener("click", refreshRemoteSessions);
  }

  // ── Tab switching ──────────────────────────────────────

  function switchTab(tabName) {
    state.activeTab = tabName;
    els.tabMock.className = "tab" + (tabName === "mock" ? " active" : "");
    els.tabRemote.className = "tab" + (tabName === "remote" ? " active" : "");
    els.mockTab.className = "tab-content" + (tabName === "mock" ? " active" : "");
    els.remoteTab.className = "tab-content" + (tabName === "remote" ? " active" : "");
    if (tabName === "remote") {
      refreshRemoteSessions();
    }
  }

  // ── API helper ─────────────────────────────────────────

  function api(path, options) {
    var request = options || {};
    var headers = Object.assign({}, request.headers || {});
    if (request.body !== undefined && !headers["Content-Type"]) {
      headers["Content-Type"] = "application/json";
    }
    setApiState("接口请求中");
    return fetch(path, Object.assign({}, request, { headers: headers }))
      .then(function (res) {
        return res.text().then(function (text) {
          var data = text ? safeJson(text) : {};
          if (!res.ok) {
            throw normalizeError(data, res.statusText || "HTTP " + res.status);
          }
          if (data && data.ok === false) {
            throw normalizeError(data, data.message || "请求失败");
          }
          setApiState("接口正常");
          return data;
        });
      })
      .catch(function (err) {
        setApiState("接口异常");
        throw err;
      });
  }

  function safeJson(text) {
    try {
      return JSON.parse(text);
    } catch (err) {
      return { ok: false, message: text || "接口返回不是合法 JSON" };
    }
  }

  function normalizeError(data, fallback) {
    var err = new Error((data && data.message) || fallback);
    err.payload = data || {};
    return err;
  }

  // ── Mock tab data functions ────────────────────────────

  function refreshAll() {
    refreshTargets();
    if (state.activeTab === "remote") refreshRemoteSessions();
  }

  function refreshTargets() {
    return api("/api/targets")
      .then(function (data) {
        state.targets = Array.isArray(data) ? data : data.targets || [];
        if (!state.selectedPid && state.targets.length) {
          state.selectedPid = String(state.targets[0].pid);
        }
        renderTargets();
        refreshScripts();
        return refreshOverview();
      })
      .catch(showError);
  }

  function refreshOverview() {
    if (!state.selectedPid) {
      state.overview = null;
      renderOverview();
      return Promise.resolve();
    }
    return api("/api/mock/" + encodeURIComponent(state.selectedPid) + "/overview")
      .then(function (data) {
        state.overview = data || {};
        renderOverview();
      })
      .catch(function (err) {
        state.overview = null;
        renderOverview();
        showError(err);
      });
  }

  function refreshScripts() {
    if (!state.selectedPid) {
      state.scripts = [];
      renderScripts();
      return Promise.resolve();
    }
    return api("/api/mock/" + encodeURIComponent(state.selectedPid) + "/scripts")
      .then(function (data) {
        state.scripts = data.scripts || [];
        renderScripts();
      })
      .catch(function (err) {
        state.scripts = [];
        renderScripts();
        // 未挂载时无脚本目录可定位，属正常态，不弹错误打扰
        if (!(err && err.payload && err.payload.code === "not_attached")) {
          showError(err);
        }
      });
  }

  function attachSelectedTarget() {
    if (!state.selectedPid) return showMessage("请先选择一个 JVM 进程。");
    var scriptDir = els.scriptDir.value.trim();
    var body = scriptDir ? { scriptDir: scriptDir } : {};
    api("/api/mock/" + encodeURIComponent(state.selectedPid) + "/attach", {
      method: "POST",
      body: JSON.stringify(body)
    })
      .then(function () {
        showMessage("挂载完成。");
        refreshTargets();
      })
      .catch(showError);
  }

  function postTargetAction(action) {
    if (!state.selectedPid) return showMessage("请先选择一个 JVM 进程。");
    api("/api/mock/" + encodeURIComponent(state.selectedPid) + "/" + action, {
      method: "POST",
      body: JSON.stringify({})
    })
      .then(function () {
        showMessage(targetActionLabel(action) + "完成。");
        refreshOverview();
      })
      .catch(showError);
  }

  function setRuleEnabled(rule, enabled) {
    if (!state.selectedPid || !rule.id) return;
    var action = enabled ? "enable" : "disable";
    api("/api/mock/" + encodeURIComponent(state.selectedPid) + "/rule/" + encodeURIComponent(rule.id) + "/" + action, {
      method: "POST",
      body: JSON.stringify({})
    })
      .then(function () {
        showMessage("规则已" + (enabled ? "启用" : "停用") + ": " + rule.id);
        refreshOverview();
      })
      .catch(showError);
  }

  function openScript(file) {
    api("/api/mock/" + encodeURIComponent(state.selectedPid) + "/scripts/" + encodePath(file))
      .then(function (data) {
        state.currentScript = data.file || file;
        els.scriptPath.value = state.currentScript;
        els.scriptEditor.value = data.content || "";
        renderValidation(data.validation);
        renderScripts();
      })
      .catch(showError);
  }

  function createScriptDraft() {
    state.currentScript = "";
    els.scriptPath.value = "new.mock.json";
    els.scriptEditor.value = "[\n  {\n    \"id\": \"sample-rule\",\n    \"className\": \"com.example.Service\",\n    \"method\": \"methodName\",\n    \"parameterTypes\": [],\n    \"returns\": \"mock-value\",\n    \"enabled\": true\n  }\n]\n";
    renderValidation(null);
    els.scriptPath.focus();
  }

  function saveScript() {
    var file = els.scriptPath.value.trim();
    if (!file) return showMessage("请先填写脚本文件名。");
    if (!state.selectedPid) return showMessage("请先选择并挂载一个 JVM 进程。");
    api("/api/mock/" + encodeURIComponent(state.selectedPid) + "/scripts/" + encodePath(file), {
      method: "PUT",
      body: JSON.stringify({ content: els.scriptEditor.value })
    })
      .then(function (data) {
        state.currentScript = data.file || file;
        renderValidation(data.validation);
        showMessage("已保存 " + state.currentScript + "，正在重载…");
        refreshScripts();
        postTargetAction("reload");
      })
      .catch(function (err) {
        if (err.payload && err.payload.validation) {
          renderValidation(err.payload.validation);
        }
        showError(err);
      });
  }

  function deleteScript() {
    var file = els.scriptPath.value.trim() || state.currentScript;
    if (!file) return showMessage("请先填写脚本文件名。");
    if (!state.selectedPid) return showMessage("请先选择并挂载一个 JVM 进程。");
    if (!window.confirm("确认删除脚本 " + file + "?")) return;
    api("/api/mock/" + encodeURIComponent(state.selectedPid) + "/scripts/" + encodePath(file), { method: "DELETE" })
      .then(function () {
        state.currentScript = "";
        els.scriptPath.value = "";
        els.scriptEditor.value = "";
        renderValidation(null);
        showMessage("已删除 " + file);
        refreshScripts();
        postTargetAction("reload");
      })
      .catch(showError);
  }

  function startPolling() {
    if (state.pollTimer) window.clearInterval(state.pollTimer);
    state.pollTimer = window.setInterval(function () {
      if (state.activeTab === "mock" && state.selectedPid) refreshOverview();
    }, POLL_MS);
  }

  // ── Remote tab: execution + job polling ────────────────

  function executeRemoteMock() {
    var content = els.remoteScriptEditor.value.trim();
    if (!content) return showMessage("请先在编辑器中编写 Mock 规则。");
    var rules;
    try {
      rules = JSON.parse(content);
    } catch (parseErr) {
      renderRemoteValidation({ ok: false, errors: [{ message: "JSON 解析失败: " + parseErr.message }] });
      return;
    }
    var host = els.remoteHost.value.trim();
    var port = Number(els.remotePort.value);
    if (!host) return showMessage("请填写远程地址。");
    if (!port || port <= 0) return showMessage("请填写有效的端口号。");
    var ttlSeconds = Number(els.remoteTtl.value) || 300;
    var maxHits = Number(els.remoteMaxHits.value) || 1;
    var body = { host: host, port: port, rules: Array.isArray(rules) ? rules : [rules], ttlSeconds: ttlSeconds, maxHits: maxHits };
    els.executeRemoteMock.disabled = true;
    els.cancelRemoteJob.disabled = false;
    renderRemoteJobStatus({ status: "starting" });
    api("/api/remote/execute", {
      method: "POST",
      body: JSON.stringify(body)
    })
      .then(function (data) {
        state.activeJobId = data.job_id;
        showMessage("远程 mock 任务已启动: " + data.job_id);
        startJobPolling();
      })
      .catch(function (err) {
        els.executeRemoteMock.disabled = false;
        els.cancelRemoteJob.disabled = true;
        renderRemoteJobStatus({ status: "failed", error: { message: (err && err.message) || "启动失败" } });
        showError(err);
      });
  }

  function cancelRemoteJob() {
    if (!state.activeJobId) return;
    api("/api/remote/jobs/" + encodeURIComponent(state.activeJobId) + "/cancel", {
      method: "POST",
      body: JSON.stringify({})
    })
      .then(function (data) {
        showMessage(data.canceled ? "任务已取消。" : "任务无法取消（可能已结束）。");
        stopJobPolling();
        resetRemoteJobUI();
      })
      .catch(showError);
  }

  function startJobPolling() {
    stopJobPolling();
    state.jobPollTimer = window.setInterval(function () {
      refreshJobStatus();
    }, JOB_POLL_MS);
    refreshJobStatus();
  }

  function stopJobPolling() {
    if (state.jobPollTimer) {
      window.clearInterval(state.jobPollTimer);
      state.jobPollTimer = null;
    }
  }

  function refreshJobStatus() {
    if (!state.activeJobId) return;
    api("/api/remote/jobs/" + encodeURIComponent(state.activeJobId))
      .then(function (data) {
        var job = data.job || data;
        state.activeJob = job;
        renderRemoteJobStatus(job);
        if (job.status === "succeeded" || job.status === "failed" || job.status === "canceled") {
          stopJobPolling();
          resetRemoteJobUI();
          refreshRemoteSessions();
        }
      })
      .catch(function (err) {
        stopJobPolling();
        resetRemoteJobUI();
        showError(err);
      });
  }

  function resetRemoteJobUI() {
    state.activeJobId = null;
    state.activeJob = null;
    els.executeRemoteMock.disabled = false;
    els.cancelRemoteJob.disabled = true;
  }

  function renderRemoteJobStatus(job) {
    if (!job || !job.status) {
      els.remoteJobStatus.textContent = "暂无运行中任务。";
      els.remoteJobStatus.className = "job-status";
      return;
    }
    var status = job.status;
    var appliedCount = 0;
    var failureCount = 0;
    if (job.result && job.result.data) {
      var resultData = job.result.data;
      appliedCount = Array.isArray(resultData.applied) ? resultData.applied.length : 0;
      failureCount = Array.isArray(resultData.failures) ? resultData.failures.length : 0;
    }
    if (status === "starting" || status === "running") {
      els.remoteJobStatus.className = "job-status running";
      els.remoteJobStatus.textContent = "⏳ 运行中…  已命中 " + appliedCount + " 次" + (failureCount ? "，失败 " + failureCount + " 次" : "");
    } else if (status === "succeeded") {
      els.remoteJobStatus.className = "job-status succeeded";
      els.remoteJobStatus.textContent = "✓ 完成 — 命中 " + appliedCount + " 次" + (failureCount ? "，失败 " + failureCount + " 次" : "");
    } else if (status === "failed") {
      var errMsg = (job.error && job.error.message) || "未知错误";
      els.remoteJobStatus.className = "job-status failed";
      els.remoteJobStatus.textContent = "✗ 失败: " + errMsg;
    } else if (status === "canceled") {
      els.remoteJobStatus.className = "job-status canceled";
      els.remoteJobStatus.textContent = "⊘ 已取消";
    }
  }

  function renderRemoteValidation(validation) {
    els.remoteValidationBox.innerHTML = "";
    els.remoteValidationBox.className = "validation";
    if (!validation) {
      els.remoteValidationBox.textContent = "编辑后点击「执行远程 Mock」会自动校验规则。";
      return;
    }
    var ok = validation.ok !== false;
    els.remoteValidationBox.className = "validation " + (ok ? "valid" : "invalid");
    els.remoteValidationBox.textContent = ok ? "校验通过。" : "校验失败，请根据错误信息修正。";
    var errors = validation.errors || validation.messages || [];
    if (errors.length) {
      var list = document.createElement("ul");
      errors.forEach(function (entry) {
        var li = document.createElement("li");
        li.textContent = formatValidationError(entry);
        list.appendChild(li);
      });
      els.remoteValidationBox.appendChild(list);
    }
  }

  // ── Remote tab: sessions ───────────────────────────────

  function refreshRemoteSessions() {
    return api("/api/remote/sessions")
      .then(function (data) {
        state.remoteSessions = data.sessions || [];
        renderRemoteSessions();
      })
      .catch(showError);
  }

  function openRemoteSession(sid) {
    api("/api/remote/sessions/" + encodeURIComponent(sid))
      .then(function (data) {
        state.selectedRemoteSession = sid;
        els.remoteSessionDetail.textContent = formatSessionDetail(data.session || data);
        renderRemoteSessions();
      })
      .catch(showError);
  }

  // ── Status & rendering ─────────────────────────────────

  function setApiState(text) {
    els.apiState.textContent = text;
    els.apiState.className = "pill " + (text.indexOf("异常") >= 0 ? "bad" : text.indexOf("正常") >= 0 ? "good" : "");
  }

  function renderTargets() {
    els.targetList.innerHTML = "";
    if (!state.targets.length) {
      els.targetList.appendChild(emptyNode("未扫描到 JVM 进程。请确认目标 Java 进程正在运行。"));
      return;
    }
    state.targets.forEach(function (target) {
      var pid = String(target.pid);
      var item = buttonItem(pid === state.selectedPid, function () {
        state.selectedPid = pid;
        renderTargets();
        refreshScripts();
        refreshOverview();
      });
      item.appendChild(itemMain(pid, target.main_class || "未知主类", target.endpoint || "未发现控制端点"));
      item.appendChild(statusBadge(target.mock_attached ? "已挂载" : "未挂载", target.mock_attached ? "good" : "warn"));
      els.targetList.appendChild(item);
    });
  }

  function renderOverview() {
    var data = state.overview || {};
    var target = data.target || selectedTarget() || {};
    var health = data.health || {};
    renderSummary(target, health);
    renderRules(data.rules || [], data.metrics || {});
    updateScriptDir();
  }

  function renderSummary(target, health) {
    els.targetSummary.innerHTML = "";
    [
      ["PID", state.selectedPid || target.pid || "-"],
      ["主类", target.main_class || target.mainClass || "-"],
      ["控制端点", target.endpoint || "-"],
      ["健康状态", translateHealth(health.status || health.state || valueText(health) || "-")]
    ].forEach(function (pair) {
      var node = document.createElement("div");
      node.className = "summary-cell";
      node.innerHTML = "<span></span><strong></strong>";
      node.querySelector("span").textContent = pair[0];
      node.querySelector("strong").textContent = pair[1];
      els.targetSummary.appendChild(node);
    });
  }

  function renderRules(rules, metrics) {
    els.ruleList.innerHTML = "";
    if (!Array.isArray(rules) || !rules.length) {
      els.ruleList.appendChild(emptyNode("当前目标未加载规则。保存脚本后会自动重载生效。"));
      return;
    }
    var metricsById = indexMetrics(metrics);
    rules.forEach(function (rule) {
      els.ruleList.appendChild(buildRuleRow(rule, metricsById[rule.id]));
    });
  }

  function indexMetrics(metrics) {
    var map = {};
    var rows = metrics && Array.isArray(metrics.metrics) ? metrics.metrics : [];
    rows.forEach(function (entry) {
      if (entry && entry.id != null) map[entry.id] = entry;
    });
    return map;
  }

  function buildRuleRow(rule, metric) {
    var row = document.createElement("div");
    row.className = "rule-row";

    var head = document.createElement("div");
    head.className = "rule-head";
    var params = Array.isArray(rule.parameterTypes) ? rule.parameterTypes.join(", ") : "";
    var signature = (rule.className || rule.class_name || "-") + "#" + (rule.method || "-");
    head.appendChild(itemMain(rule.id || "-", signature, params));
    head.appendChild(buildHitMeta(rule, metric));
    head.appendChild(statusBadge(rule.enabled === false ? "已停用" : "已启用", rule.enabled === false ? "warn" : "good"));

    var recent = buildRecent(metric && metric.recent);
    recent.hidden = true;
    head.appendChild(buildRuleActions(rule, recent));

    row.appendChild(head);
    row.appendChild(recent);
    return row;
  }

  function buildHitMeta(rule, metric) {
    var hitCount = Number(rule.hitCount != null ? rule.hitCount : (metric && metric.hitCount) || 0);
    var lastHitAt = rule.lastHitAt != null ? rule.lastHitAt : (metric && metric.lastHitAt);
    var hit = document.createElement("span");
    hit.className = "rule-hit";
    var total = document.createElement("b");
    total.textContent = "命中 " + hitCount;
    var time = document.createElement("span");
    time.textContent = lastHitAt ? formatTime(lastHitAt) : "未命中";
    hit.appendChild(total);
    hit.appendChild(time);
    return hit;
  }

  function buildRuleActions(rule, recent) {
    var actions = document.createElement("span");
    actions.className = "rule-actions";
    var toggle = document.createElement("button");
    toggle.className = "btn compact";
    toggle.type = "button";
    toggle.textContent = rule.enabled === false ? "启用" : "停用";
    toggle.addEventListener("click", function () {
      setRuleEnabled(rule, rule.enabled === false);
    });
    var expand = document.createElement("button");
    expand.className = "btn compact";
    expand.type = "button";
    expand.textContent = "▸";
    expand.addEventListener("click", function () {
      recent.hidden = !recent.hidden;
      expand.textContent = recent.hidden ? "▸" : "▾";
    });
    actions.appendChild(toggle);
    actions.appendChild(expand);
    return actions;
  }

  function buildRecent(samples) {
    var box = document.createElement("div");
    box.className = "rule-recent";
    var rows = Array.isArray(samples) ? samples.slice().reverse() : [];
    if (!rows.length) {
      var empty = document.createElement("div");
      empty.className = "recent-empty";
      empty.textContent = "暂无命中样本。规则被调用后会记录最近调用。";
      box.appendChild(empty);
      return box;
    }
    rows.forEach(function (sample) {
      var line = document.createElement("div");
      line.className = "recent-row";
      var args = Array.isArray(sample.args) ? "args=[" + sample.args.join(", ") + "]" : "";
      line.appendChild(document.createTextNode(formatTime(sample.at) + "  " + args + " → "));
      var outcome = document.createElement("span");
      outcome.className = sample.outcome === "throw" ? "out-throw" : "out-return";
      outcome.textContent = translateAction(sample.outcome);
      line.appendChild(outcome);
      box.appendChild(line);
    });
    return box;
  }

  function renderScripts() {
    els.scriptList.innerHTML = "";
    if (!state.selectedPid) {
      els.scriptList.appendChild(emptyNode("请先在左侧选择 JVM 进程。"));
      return;
    }
    var target = selectedTarget();
    if (target && target.mock_attached === false) {
      els.scriptList.appendChild(emptyNode("目标未挂载。填写脚本目录并点击「挂载」后即可编辑该目录脚本。"));
      return;
    }
    if (!state.scripts.length) {
      els.scriptList.appendChild(emptyNode("该挂载目录暂无 .mock.json。点击「新建」创建规则文件。"));
      return;
    }
    state.scripts.forEach(function (script) {
      var file = script.file || "";
      var item = buttonItem(file === state.currentScript, function () {
        openScript(file);
      });
      item.appendChild(itemMain(file, (script.ruleCount || 0) + " 条规则", formatSize(script.size) + " / " + formatTime(script.mtime)));
      els.scriptList.appendChild(item);
    });
  }

  function updateScriptDir() {
    if (!els.scriptDirLabel) return;
    var target = state.overview && state.overview.target ? state.overview.target : null;
    var dir = target && target.script_dir ? target.script_dir : null;
    els.scriptDirLabel.textContent = dir ? "脚本目录：" + dir : "脚本目录：未挂载（挂载后可编辑）";
  }

  function renderValidation(validation) {
    els.validationBox.innerHTML = "";
    els.validationBox.className = "validation";
    if (!validation) {
      els.validationBox.textContent = "尚未校验。编辑后点击「保存」会自动检查 JSON 与规则字段。";
      return;
    }
    var ok = validation.ok !== false;
    els.validationBox.className = "validation " + (ok ? "valid" : "invalid");
    els.validationBox.textContent = ok ? "校验通过。" : "校验失败，请根据错误信息修正。";
    var errors = validation.errors || validation.messages || [];
    if (errors.length) {
      var list = document.createElement("ul");
      errors.forEach(function (entry) {
        var li = document.createElement("li");
        li.textContent = formatValidationError(entry);
        list.appendChild(li);
      });
      els.validationBox.appendChild(list);
    }
  }

  function renderRemoteSessions() {
    els.remoteSessionList.innerHTML = "";
    if (!state.remoteSessions.length) {
      els.remoteSessionList.appendChild(emptyNode("暂无远程会话。执行远程 Mock 后会生成会话快照。"));
      return;
    }
    state.remoteSessions.forEach(function (session) {
      var sid = String(session.session_id || session.sid || session.id || session.sessionId || "");
      var item = buttonItem(sid === state.selectedRemoteSession, function () {
        if (sid) openRemoteSession(sid);
      });
      var ruleCount = session.rule_count != null ? session.rule_count : session.ruleCount;
      item.appendChild(itemMain(sid || "未知会话", session.host ? session.host + ":" + session.port : translateStatus(session.status) || "-", ruleCount ? ruleCount + " 条规则" : valueText(session)));
      els.remoteSessionList.appendChild(item);
    });
  }

  // ── Utility functions ──────────────────────────────────

  function selectedTarget() {
    return state.targets.find(function (target) {
      return String(target.pid) === state.selectedPid;
    });
  }

  function targetActionLabel(action) {
    if (action === "reload") return "重载";
    if (action === "reset") return "重置";
    return action;
  }

  function translateHealth(value) {
    var text = String(value || "");
    if (!text || text === "-") return "-";
    var upper = text.toUpperCase();
    if (upper === "UP" || upper === "OK" || upper === "HEALTHY") return "正常";
    if (upper === "DOWN" || upper === "ERROR" || upper === "FAILED") return "异常";
    return text;
  }

  function translateStatus(value) {
    var text = String(value || "");
    if (!text) return "";
    var lower = text.toLowerCase();
    if (lower === "success" || lower === "finished" || lower === "completed") return "已完成";
    if (lower === "running") return "运行中";
    if (lower === "failed" || lower === "error") return "失败";
    if (lower === "timeout" || lower === "timed_out") return "超时";
    return text;
  }

  function formatSessionDetail(session) {
    if (!session || typeof session !== "object") return "会话详情为空。";
    var lines = [
      "会话ID: " + valueText(session.session_id || session.sessionId || session.id || "-"),
      "目标地址: " + valueText(session.host || "-") + ":" + valueText(session.port || "-"),
      "规则数量: " + valueText(session.rule_count != null ? session.rule_count : session.ruleCount || 0),
      "开始时间: " + formatTime(session.started_at || session.startedAt),
      "结束时间: " + formatTime(session.finished_at || session.finishedAt)
    ];
    appendEventSection(lines, "命中记录", session.applied, formatAppliedEvent);
    appendEventSection(lines, "超时记录", session.timeouts, function (entry) {
      return "- 规则: " + valueText(entry && entry.rule_id || "-");
    });
    appendEventSection(lines, "失败记录", session.failures, function (entry) {
      return "- 规则: " + valueText(entry && entry.rule_id || "-") + "，原因: " + valueText(entry && entry.message || "-");
    });
    appendEventSection(lines, "规则清单", session.rules, function (entry) {
      var params = Array.isArray(entry && entry.parameterTypes) ? entry.parameterTypes.join(", ") : "";
      return "- " + valueText(entry && entry.id || "-") + " / " + valueText(entry && entry.className || "-") + "#" + valueText(entry && entry.method || "-") + (params ? " (" + params + ")" : "");
    });
    return lines.join("\n");
  }

  function appendEventSection(lines, title, items, formatter) {
    lines.push("");
    lines.push(title + ":");
    if (!Array.isArray(items) || !items.length) {
      lines.push("- 无");
      return;
    }
    items.forEach(function (entry) {
      lines.push(formatter(entry || {}));
    });
  }

  function formatAppliedEvent(entry) {
    return "- 规则: " + valueText(entry && entry.rule_id || "-") + "，动作: " + translateAction(entry && entry.action) + "，次数: " + valueText(entry && entry.hit || 0);
  }

  function translateAction(value) {
    var text = String(value || "");
    if (text === "return") return "返回 mock 值";
    if (text === "throw") return "抛出异常";
    return text || "-";
  }

  function formatValidationError(entry) {
    if (typeof entry === "string") return translateValidationMessage(entry);
    if (!entry || typeof entry !== "object") return valueText(entry);
    var parts = [];
    if (entry.file) parts.push("文件 " + entry.file);
    if (entry.id) parts.push("规则 " + entry.id);
    parts.push(translateValidationMessage(entry.message || JSON.stringify(entry)));
    return parts.join(": ");
  }

  function translateValidationMessage(message) {
    var text = String(message || "");
    return text
      .replace(/failed to parse json:/g, "JSON 解析失败:")
      .replace(/rule document must be an object or array/g, "规则文件必须是对象或数组")
      .replace(/rule must be an object/g, "每条规则必须是对象")
      .replace(/id is required/g, "缺少 id")
      .replace(/className is required/g, "缺少 className")
      .replace(/method is required/g, "缺少 method")
      .replace(/parameterTypes must be an array/g, "parameterTypes 必须是数组")
      .replace(/parameterTypes entries must be non-empty strings/g, "parameterTypes 内每一项都必须是非空字符串")
      .replace(/priority must be an integer/g, "priority 必须是整数")
      .replace(/throws must be an object/g, "throws 必须是对象")
      .replace(/throws\.className is required/g, "throws.className 必填")
      .replace(/returns and throws are mutually exclusive/g, "returns 和 throws 不能同时配置")
      .replace(/one of returns or throws is required/g, "returns 和 throws 至少配置一个")
      .replace(/duplicate id:/g, "重复 id:")
      .replace(/unsupported when expression:/g, "不支持的 when 表达式:");
  }

  function valueText(value) {
    if (value == null) return "";
    if (typeof value === "object") return JSON.stringify(value);
    return String(value);
  }

  function encodePath(path) {
    return String(path).split("/").map(encodeURIComponent).join("/");
  }

  function formatSize(size) {
    var n = Number(size);
    if (!Number.isFinite(n)) return "-";
    if (n < 1024) return n + " B";
    return (n / 1024).toFixed(1) + " KiB";
  }

  function formatTime(value) {
    if (!value) return "-";
    var d = new Date(value);
    if (Number.isNaN(d.getTime())) return String(value);
    return d.toLocaleString();
  }

  function buttonItem(active, onClick) {
    var button = document.createElement("button");
    button.className = "list-item" + (active ? " active" : "");
    button.type = "button";
    button.addEventListener("click", onClick);
    return button;
  }

  function itemMain(title, meta, sub) {
    var wrap = document.createElement("span");
    wrap.className = "item-main";
    var titleNode = document.createElement("strong");
    var metaNode = document.createElement("span");
    var subNode = document.createElement("small");
    titleNode.textContent = title;
    metaNode.textContent = meta;
    subNode.textContent = sub || "";
    wrap.appendChild(titleNode);
    wrap.appendChild(metaNode);
    wrap.appendChild(subNode);
    return wrap;
  }

  function statusBadge(text, tone) {
    var badge = document.createElement("span");
    badge.className = "badge " + (tone || "");
    badge.textContent = text;
    return badge;
  }

  function emptyNode(text) {
    var node = document.createElement("div");
    node.className = "empty";
    node.textContent = text;
    return node;
  }

  function showError(err) {
    var payload = err && err.payload;
    var suffix = payload && payload.code ? " [" + payload.code + "]" : "";
    showMessage(translateApiError((err && err.message) || "请求失败") + suffix);
  }

  function translateApiError(message) {
    var text = String(message || "");
    return text
      .replace(/mock script validation failed/g, "脚本校验失败")
      .replace(/script path is required/g, "请先填写脚本文件名")
      .replace(/script path must end with \.mock\.json/g, "脚本文件名必须以 .mock.json 结尾")
      .replace(/script path escapes mock script directory/g, "脚本路径不能跳出 mock 脚本目录")
      .replace(/mock script not found:/g, "未找到脚本:")
      .replace(/pid must be a positive integer/g, "PID 必须是正整数")
      .replace(/Expected GET, PUT, or DELETE/g, "该接口只支持 GET、PUT 或 DELETE")
      .replace(/Expected GET/g, "该接口只支持 GET")
      .replace(/Expected POST/g, "该接口只支持 POST")
      .replace(/route not found/g, "接口不存在")
      .replace(/mock route not found/g, "mock 接口不存在")
      .replace(/remote route not found/g, "远程会话接口不存在")
      .replace(/remote-mock session not found:/g, "未找到远程会话:")
      .replace(/job not found:/g, "未找到任务:");
  }

  function showMessage(text) {
    els.toast.textContent = text;
    els.toast.classList.add("show");
    window.clearTimeout(showMessage.timer);
    showMessage.timer = window.setTimeout(function () {
      els.toast.classList.remove("show");
    }, 3500);
  }
})();
