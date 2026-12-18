(function () {
  var API_URL = location.hostname === 'adblock.112589.xyz'
    ? '/api/vote'
    : 'https://adblock.112589.xyz/api/vote';

  var els = {
    eyebrow: document.getElementById('vote-eyebrow'),
    title: document.getElementById('vote-title'),
    subtitle: document.getElementById('vote-subtitle'),
    meta: document.getElementById('vote-meta'),
    loading: document.getElementById('vote-loading'),
    error: document.getElementById('vote-error'),
    errorText: document.getElementById('vote-error-text'),
    retry: document.getElementById('vote-retry'),
    empty: document.getElementById('vote-empty'),
    body: document.getElementById('vote-body'),
    banner: document.getElementById('vote-banner'),
    bannerText: document.getElementById('vote-banner-text'),
    options: document.getElementById('vote-options'),
    noteWrap: document.getElementById('vote-note-wrap'),
    note: document.getElementById('vote-note'),
    noteCount: document.getElementById('vote-note-count'),
    inlineErr: document.getElementById('vote-inline-err'),
    actions: document.getElementById('vote-actions'),
    submit: document.getElementById('vote-submit'),
    archives: document.getElementById('vote-archives'),
    archivesSummary: document.getElementById('vote-archives-summary'),
    archivesList: document.getElementById('vote-archives-list')
  };

  var state = {
    poll: null,
    archives: [],
    selected: [],
    submitting: false,
    bannerMessage: ''
  };

  function esc(str) {
    return String(str == null ? '' : str)
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;');
  }

  function showOnly(section) {
    els.loading.hidden = section !== 'loading';
    els.error.hidden = section !== 'error';
    els.empty.hidden = section !== 'empty';
    els.body.hidden = section !== 'body';
  }

  function setInlineError(msg) {
    if (!msg) {
      els.inlineErr.hidden = true;
      els.inlineErr.textContent = '';
    } else {
      els.inlineErr.hidden = false;
      els.inlineErr.textContent = msg;
    }
  }

  function renderArchives() {
    if (!state.archives || !state.archives.length) {
      els.archives.hidden = true;
      return;
    }
    els.archives.hidden = false;
    els.archivesSummary.textContent = '往期投票归档（' + state.archives.length + '）';
    els.archivesList.innerHTML = state.archives.map(function (ap) {
      var rows = (ap.options || []).map(function (o, idx) {
        return '<div class="vote-arch-row"><span>' + (idx + 1) + '. ' + esc(o.title) +
          '</span><strong>' + Number(o.percent || 0) + '%</strong></div>';
      }).join('');
      return '<article class="vote-arch-card"><div class="vote-arch-head"><h3>' + esc(ap.title) +
        '</h3><span>已结束 · ' + Number(ap.total_voters || 0) + ' 人</span></div><div class="vote-arch-rows">' +
        rows + '</div></article>';
    }).join('');
  }

  function renderPoll() {
    var poll = state.poll;
    if (!poll) {
      showOnly('empty');
      return;
    }
    var isOpen = poll.status === 'open';
    var locked = poll.has_voted || !isOpen;
    var maxSel = Math.max(1, Number(poll.max_select) || 1);

    els.eyebrow.textContent = poll.eyebrow || (isOpen ? '功能路线投票 · 进行中' : '功能路线投票 · 已截止');
    els.title.textContent = poll.title || '功能路线投票';
    els.subtitle.textContent = (maxSel === 1 ? '单选' : '最多可选 ' + maxSel + ' 项') +
      ' · 免登录匿名提交 · 不收集设备识别信息';

    var metaParts = ['已参与 ' + Number(poll.total_voters || 0) + ' 人'];
    if (poll.closes_label) metaParts.push((isOpen ? '截止 ' : '已截止 ') + poll.closes_label);
    els.meta.textContent = metaParts.join(' · ');
    els.meta.hidden = false;

    var resMap = {};
    if (Array.isArray(poll.results)) {
      poll.results.forEach(function (r) { resMap[r.id] = r; });
    }
    var pickedSet = {};
    (locked ? (poll.your_choices || []) : state.selected).forEach(function (id) { pickedSet[id] = true; });

    els.options.innerHTML = '';
    (poll.options || []).forEach(function (opt) {
      var isPicked = !!pickedSet[opt.id];
      var res = resMap[opt.id];
      var showRes = locked && !!res;
      var pct = showRes ? Number(res.percent || 0) : 0;
      var votes = showRes ? Number(res.votes || 0) : 0;

      var btn = document.createElement('button');
      btn.type = 'button';
      btn.disabled = locked || state.submitting;
      btn.className = 'vote-opt' + (isPicked ? ' is-selected' : '') + (locked ? ' is-locked' : '');
      btn.setAttribute('aria-pressed', isPicked ? 'true' : 'false');

      var barHtml = showRes
        ? '<span class="vote-opt-bar' + (isPicked ? ' is-selected' : '') + '" style="width:' + pct + '%"></span>'
        : '';
      var indicatorHtml = locked
        ? ''
        : '<span class="vote-opt-check' + (maxSel === 1 ? ' is-radio' : '') + (isPicked ? ' is-selected' : '') +
          '" aria-hidden="true">' + (isPicked ? '✓' : '') + '</span>';
      var pickedBadge = (locked && isPicked)
        ? '<span class="vote-opt-tag">已选</span>'
        : '';
      var statHtml = showRes
        ? '<span class="vote-opt-stat"><strong>' + pct + '%</strong><small>' + votes + ' 票</small></span>'
        : '';

      btn.innerHTML = barHtml +
        '<span class="vote-opt-inner">' +
          '<span class="vote-opt-left">' +
            indicatorHtml +
            '<span class="vote-opt-copy">' +
              '<span class="vote-opt-title">' + esc(opt.title) + pickedBadge + '</span>' +
              (opt.desc ? '<span class="vote-opt-desc">' + esc(opt.desc) + '</span>' : '') +
            '</span>' +
          '</span>' +
          statHtml +
        '</span>';

      if (!locked) {
        btn.addEventListener('click', function () {
          toggleChoice(opt.id, maxSel);
        });
      }
      els.options.appendChild(btn);
    });

    if (locked) {
      els.banner.hidden = false;
      els.bannerText.textContent = state.bannerMessage ||
        (poll.has_voted ? '已收到你的投票，感谢参与！当前实时结果如下：' : '本期投票已截止，以下为最终统计结果：');
      els.noteWrap.hidden = true;
      els.actions.hidden = true;
      setInlineError('');
    } else {
      els.banner.hidden = true;
      els.noteWrap.hidden = false;
      els.actions.hidden = false;
      els.submit.disabled = state.submitting || state.selected.length === 0;
      if (state.submitting) {
        els.submit.textContent = '正在提交…';
      } else if (state.selected.length === 0) {
        els.submit.textContent = '请先选择至少 1 项';
      } else {
        els.submit.textContent = '提交投票（已选 ' + state.selected.length + ' 项）';
      }
    }

    showOnly('body');
  }

  function toggleChoice(id, maxSel) {
    setInlineError('');
    var idx = state.selected.indexOf(id);
    if (maxSel === 1) {
      state.selected = idx >= 0 ? [] : [id];
    } else if (idx >= 0) {
      state.selected.splice(idx, 1);
    } else if (state.selected.length < maxSel) {
      state.selected.push(id);
    } else {
      state.selected.shift();
      state.selected.push(id);
    }
    renderPoll();
  }

  function loadPoll() {
    showOnly('loading');
    setInlineError('');
    fetch(API_URL, { method: 'GET', credentials: 'omit' })
      .then(function (resp) {
        if (!resp.ok) throw new Error('HTTP ' + resp.status);
        return resp.json();
      })
      .then(function (data) {
        if (!data || !data.ok) throw new Error('invalid_response');
        state.poll = data.active || null;
        state.archives = Array.isArray(data.archives) ? data.archives : [];
        state.selected = [];
        state.bannerMessage = '';
        renderArchives();
        renderPoll();
      })
      .catch(function () {
        els.errorText.textContent = '暂时无法连接投票服务，请检查网络后重试。';
        showOnly('error');
      });
  }

  function submitVote() {
    if (!state.poll || state.submitting || state.selected.length === 0) return;
    state.submitting = true;
    setInlineError('');
    renderPoll();

    var note = (els.note.value || '').trim().slice(0, 120);
    fetch(API_URL, {
      method: 'POST',
      credentials: 'omit',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        poll_id: state.poll.id,
        choices: state.selected,
        note: note
      })
    })
      .then(function (resp) {
        return resp.json().then(function (data) { return { status: resp.status, data: data }; });
      })
      .then(function (res) {
        state.submitting = false;
        var d = res.data || {};
        if (res.status === 200 && d.ok) {
          state.poll.has_voted = true;
          state.poll.your_choices = d.your_choices || state.selected.slice();
          state.poll.total_voters = d.total_voters;
          state.poll.results = d.results;
          state.bannerMessage = note
            ? '已收到你的投票与补充建议，感谢参与！'
            : '已收到你的投票，感谢参与！当前实时结果如下：';
          renderPoll();
          return;
        }
        if (res.status === 409 && d.has_voted) {
          state.poll.has_voted = true;
          state.poll.your_choices = d.your_choices || [];
          state.poll.total_voters = d.total_voters;
          state.poll.results = d.results;
          state.bannerMessage = d.message || '你已参与过本次投票，以下为当前实时结果：';
          renderPoll();
          return;
        }
        setInlineError(d.message || '提交失败，请稍后重试。');
        renderPoll();
      })
      .catch(function () {
        state.submitting = false;
        setInlineError('网络异常，提交失败，请稍后重试。');
        renderPoll();
      });
  }

  els.note.addEventListener('input', function () {
    els.noteCount.textContent = els.note.value.length + ' / 120';
  });
  els.submit.addEventListener('click', submitVote);
  els.retry.addEventListener('click', loadPoll);

  loadPoll();
})();
