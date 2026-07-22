/* ============================================
   Aviation Inventory - 公共脚本 app.js
   作用: 统一请求封装 + 数据三态(加载/空/错误)
        + 弹窗交互(Esc/遮罩/.show类) + 删除二次确认
        + 用户信息填充 + 导航时钟 + toast + 回车搜索
   依赖: jQuery 3.7.0
   设计语言: 与 style.css 一致（科技蓝/玻璃拟态）
   ============================================ */
(function () {
  'use strict';

  var Aviation = (window.Aviation = window.Aviation || {});

  /* ---------- HTML 转义（防 XSS） ---------- */
  function escapeHtml(str) {
    if (str === null || str === undefined) return '';
    return String(str)
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;')
      .replace(/'/g, '&#39;');
  }
  Aviation.escapeHtml = escapeHtml;

  /* ---------- 统一请求封装 ----------
   * requestJSON(url, opts) -> Promise<{ok, code, msg, data}>
   *   opts: { method:'GET'|'POST', data:object|string, contentType:'json'|'form' }
   * 统一处理: 网络失败 / HTTP错误 / 返回非JSON / code !== 200
   * 永不 reject，调用方用 .then(r => if(r.ok){...} else {...}) 即可
   */
  function requestJSON(url, opts) {
    opts = opts || {};
    var method = (opts.method || 'GET').toUpperCase();
    var ajaxOpts = { url: url, type: method, dataType: 'json' };

    if (opts.data !== undefined) {
      // POST 用 JSON body（与后端 getInputStream 读取一致）
      if (method === 'POST' || opts.contentType === 'json') {
        ajaxOpts.contentType = 'application/json;charset=UTF-8';
        ajaxOpts.data = typeof opts.data === 'string' ? opts.data : JSON.stringify(opts.data);
      } else {
        ajaxOpts.data = opts.data; // GET query string
      }
    }

    return new Promise(function (resolve) {
      $.ajax(ajaxOpts)
        .done(function (resp) {
          // 标准结构 {code,msg,data}
          if (resp && typeof resp === 'object' && 'code' in resp) {
            if (resp.code === 200) {
              resolve({ ok: true, code: 200, msg: resp.msg || '成功', data: resp.data, raw: resp });
            } else {
              resolve({ ok: false, code: resp.code, msg: resp.msg || ('业务异常 code=' + resp.code), data: resp.data, raw: resp });
            }
          } else {
            // 非标准结构，直接当作成功数据
            resolve({ ok: true, code: 200, msg: '成功', data: resp, raw: resp });
          }
        })
        .fail(function (xhr) {
          var msg;
          if (xhr.status === 401) msg = '登录已失效，请重新登录';
          else if (xhr.status === 500) msg = '服务器错误，请检查后端或数据库连接';
          else if (xhr.status === 0) msg = '无法连接服务，请检查 Tomcat 是否启动';
          else msg = '请求失败 (HTTP ' + xhr.status + ')';
          // 尝试从响应里抠后端异常文本
          if (xhr.responseText) {
            var m = /"msg"\s*:\s*"([^"]+)"/.exec(xhr.responseText);
            if (m) msg = msg + '：' + m[1];
          }
          resolve({ ok: false, code: xhr.status || 0, msg: msg, data: null });
        });
    });
  }
  Aviation.requestJSON = requestJSON;

  /* ---------- 数据三态渲染 ----------
   * showState(target, state, opts)
   *   target: jQuery 选择器或元素
   *   state: 'loading' | 'empty' | 'error'
   *   opts: { text, action(html), retry:fn }
   * 调用方: showState 后 return false 中断渲染
   */
  function showState(target, state, opts) {
    opts = opts || {};
    var $t = $(target);
    var html = '';
    if (state === 'loading') {
      html =
        '<div class="state-box state-loading">' +
        '<span class="state-spinner"></span>' +
        '<span class="state-text">' + escapeHtml(opts.text || '正在接入数据...') + '</span>' +
        '</div>';
    } else if (state === 'empty') {
      html =
        '<div class="state-box state-empty">' +
        '<span class="state-icon">∅</span>' +
        '<span class="state-text">' + escapeHtml(opts.text || '暂无数据') + '</span>' +
        (opts.action || '') +
        '</div>';
    } else if (state === 'error') {
      html =
        '<div class="state-box state-error">' +
        '<span class="state-icon">!</span>' +
        '<span class="state-text">' + escapeHtml(opts.text || '数据加载失败') + '</span>' +
        (opts.retry ? '<button class="state-retry btn btn-sm btn-ghost">重试</button>' : '') +
        '</div>';
    }
    $t.html(html);
    if (state === 'error' && opts.retry) {
      $t.find('.state-retry').on('click', opts.retry);
    }
    return false;
  }
  Aviation.showState = showState;

  /* 清除状态占位（有数据渲染时调用） */
  function clearState(target) {
    $(target).find('.state-box').remove();
  }
  Aviation.clearState = clearState;

  /* ---------- 弹窗交互: .show 类 + Esc + 遮罩关闭 ----------
   * 与 style.css 的 .modal-overlay.show 一致
   * showModal(overlay) / hideModal(overlay) / bindModal(overlay, opts)
   */
  function showModal(overlay) {
    $(overlay).addClass('show');
  }
  function hideModal(overlay) {
    $(overlay).removeClass('show');
  }
  function bindModal(overlay, opts) {
    opts = opts || {};
    var $o = $(overlay);
    var close = function () {
      hideModal($o);
      if (opts.onClose) opts.onClose();
    };
    $o.data('aviationClose', close);
    // 遮罩点击（点遮罩本身，非内容）
    $o.off('click.aviation').on('click.aviation', function (e) {
      if (opts.closeOnOverlay !== false && e.target === this) close();
    });
    // Esc 关闭最上层弹窗
    $(document).off('keydown.aviationModal').on('keydown.aviationModal', function (e) {
      if (e.key === 'Escape') {
        var top = $('.modal-overlay.show, .drawer-overlay.show').last();
        if (top.length) {
          var fn = top.data('aviationClose');
          if (fn) fn();
          else hideModal(top);
        }
      }
    });
    return $o;
  }
  Aviation.showModal = showModal;
  Aviation.hideModal = hideModal;
  Aviation.bindModal = bindModal;

  /* ---------- 删除二次确认 ----------
   * confirmDelete(opts) opts:{ text, confirmText, onConfirm:fn, onCancel:fn }
   * 复用一个全局 overlay，避免每页重复写
   */
  var $confirmBox = null;
  function confirmDelete(opts) {
    opts = opts || {};
    if (!$confirmBox || !$confirmBox.length) {
      $confirmBox = $(
        '<div class="modal-overlay" id="confirmDeleteOverlay">' +
        '<div class="modal confirm-modal">' +
        '<div class="modal-title"><span class="bracket">[</span>确认删除<span class="bracket">]</span></div>' +
        '<p class="confirm-text"></p>' +
        '<div class="modal-actions">' +
        '<button class="btn btn-cancel" data-act="cancel">取消</button>' +
        '<button class="btn btn-danger" data-act="ok">删除</button>' +
        '</div></div></div>'
      );
      $('body').append($confirmBox);
    }
    $confirmBox.find('.confirm-text').text(opts.text || '确定要删除吗？此操作不可恢复。');
    $confirmBox.find('[data-act="ok"]').text(opts.confirmText || '删除');
    bindModal($confirmBox, { onClose: opts.onCancel });
    showModal($confirmBox);
    $confirmBox.find('[data-act="ok"]').off('click').on('click', function () {
      hideModal($confirmBox);
      if (opts.onConfirm) opts.onConfirm();
    });
    $confirmBox.find('[data-act="cancel"]').off('click').on('click', function () {
      hideModal($confirmBox);
      if (opts.onCancel) opts.onCancel();
    });
  }
  Aviation.confirmDelete = confirmDelete;

  /* ---------- toast 提示 ---------- */
  var $toast = null;
  function toast(msg, type) {
    type = type || 'info';
    if (!$toast || !$toast.length) {
      $toast = $('<div id="aviationToast" class="aviation-toast"></div>');
      $('body').append($toast);
    }
    $toast.attr('class', 'aviation-toast toast-' + type).text(msg).addClass('show');
    clearTimeout($toast.data('timer'));
    $toast.data('timer', setTimeout(function () { $toast.removeClass('show'); }, 2200));
  }
  Aviation.toast = toast;

  /* ---------- 回车触发搜索 ---------- */
  function bindEnterSearch(input, fn) {
    $(input).on('keydown', function (e) {
      if (e.key === 'Enter') { e.preventDefault(); fn(); }
    });
  }
  Aviation.bindEnterSearch = bindEnterSearch;

  /* ---------- 用户信息填充（从 sessionStorage） ----------
   * 兼容两套导航：
   *   旧版 navbar: #currentUser（纯文本）
   *   被否那版 navbar: #navUsername 内 <b> + #navAvatar 首字母 + #navClock
   */
  function fillUser() {
    var raw = null;
    try { raw = sessionStorage.getItem('user'); } catch (e) { return; }
    if (!raw) return;
    var u = null;
    try { u = JSON.parse(raw); } catch (e) { return; }
    var name = (u && (u.realName || u.username)) || '管理员';
    $('#currentUser').text(name);                    // 旧版 navbar
    $('#navUsername b').text(name);                 // 被否那版 navbar（保留 "欢迎," 前缀）
    var avatar = (name || 'A').trim().charAt(0).toUpperCase();
    $('#navAvatar').text(avatar);                   // 被否那版头像首字母
  }
  Aviation.fillUser = fillUser;

  /* ---------- 导航栏时钟 ---------- */
  function tickClock() {
    var el = document.getElementById('navClock');
    if (!el) return;
    var d = new Date();
    function p(n) { return n < 10 ? '0' + n : '' + n; }
    el.textContent = p(d.getHours()) + ':' + p(d.getMinutes()) + ':' + p(d.getSeconds());
  }
  Aviation.tickClock = tickClock;

  /* ---------- DOM ready 自动初始化 ---------- */
  $(function () {
    fillUser();
    tickClock();
    setInterval(tickClock, 1000);
  });

})();
