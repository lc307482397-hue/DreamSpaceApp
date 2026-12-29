/*
 * 原生加速版安全验证脚本（替换站点的 powSolve-*.js）
 * 站点原脚本需要 40 万次大数平方，在 WebView 里跑 Worker 常失败退回主线程，
 * 进度长期卡在 0%~1%。这里改为调用 App 原生 BigInteger 求解（毫秒级），
 * 页面上只做进度动画，随后照常提交结果并刷新。
 */
(function () {
  function boot() {
    if (typeof PowCore === 'undefined') return;
    var ui = PowCore.createUI(document);
    if (typeof BigInt === 'undefined' && !(window.NativePow && window.NativePow.solve)) {
      ui.setStatus('当前浏览器不支持此验证', 'error');
      ui.setLogoState('error');
      return;
    }

    var finished = false;
    var startAt = Date.now();
    var timer = null;
    var challengeId = '';
    var seq = 'p' + Date.now() + Math.floor(Math.random() * 1000000);

    function animate() {
      var pct = 0;
      timer = setInterval(function () {
        if (pct >= 92) return;
        pct += Math.max(1, Math.round((92 - pct) / 10));
        if (pct > 92) pct = 92;
        ui.setStatus('正在计算 ' + pct + '%');
      }, 220);
    }

    function submit(y) {
      if (finished) return;
      finished = true;
      if (timer) clearInterval(timer);
      ui.setLogoState('complete');
      ui.setStatus('正在计算 100%');
      // 站点要求挑战下发到提交至少 1 秒（脚本里保留 3 秒，避免被判为机器提交）
      var wait = Math.max(0, 3000 - (Date.now() - startAt));
      setTimeout(function () {
        ui.setStatus('验证完成<br><span class="status-note">正在提交结果</span>');
        PowCore.submitResult(y, { challengeId: challengeId, onRetry: function () { } }).then(function (v) {
          if (v && v.response && v.response.ok && v.json && v.json.success) {
            ui.setLogoState('success');
            ui.setStatus('验证通过', 'success');
          } else {
            ui.setLogoState('error');
            ui.setStatus('验证失败', 'error');
          }
          setTimeout(function () { location.reload(); }, 400);
        }).catch(function () {
          ui.setLogoState('error');
          ui.setStatus('暂时无法提交验证结果<br><button class="retry-btn" onclick="location.reload()">重新加载</button>', 'error');
        });
      }, wait);
    }

    // 原生求解完成后的回调
    window.__powDone = function (id, y) {
      if (id === seq && y) submit(y);
    };

    // 原生不可用时的兜底：主线程分片计算
    function solveJs(N, x, t) {
      var n = BigInt('0x' + N), y = BigInt('0x' + x);
      var steps = t | 0, i = 0, chunk = Math.max(512, Math.floor(steps / 200));
      (function step() {
        var end = Math.min(steps, i + chunk);
        for (var k = i; k < end; k++) y = (y * y) % n;
        i = end;
        if (i < steps) setTimeout(step, 0);
        else submit(y.toString(16));
      })();
    }

    PowCore.fetchChallenge({ onRetry: function () { } }).then(function (ch) {
      var j = ch && ch.json;
      if (!ch || !ch.response || !ch.response.ok || !j) {
        ui.setLogoState('error');
        ui.setStatus('暂时无法完成验证<br><button class="retry-btn" onclick="location.reload()">重新加载</button>', 'error');
        return;
      }
      ui.setLogoState('working');
      ui.setStatus('正在计算 0%');
      animate();
      challengeId = j.challenge_id || window.powChallengeId || '';
      try {
        if (window.NativePow && window.NativePow.solve) {
          window.NativePow.solve(j.N, j.x, j.t, seq);
        } else {
          solveJs(j.N, j.x, j.t);
        }
      } catch (e) {
        solveJs(j.N, j.x, j.t);
      }
    }).catch(function () {
      ui.setLogoState('error');
      ui.setStatus('暂时无法完成验证<br><button class="retry-btn" onclick="location.reload()">重新加载</button>', 'error');
    });
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', boot);
  } else {
    boot();
  }
})();
