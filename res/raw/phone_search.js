// 手机只负责输入，搜索结果和历史留在电视端。
(function () {
    'use strict';
    const form = document.getElementById('search');
    const input = document.getElementById('q');
    const submit = document.getElementById('send');
    const status = document.getElementById('status');
    const words = document.getElementById('words');
    const hint = '搜索结果将在电视上显示';
    let composing = false, sending = false, suppressEnterUntil = 0;
    let timer, pending, revision = 0;
    let lastSent = '', lastSentAt = 0;

    function post(url, keyword, timeout, done) {
        const xhr = new XMLHttpRequest();
        xhr.open('POST', url);
        xhr.timeout = timeout;
        xhr.setRequestHeader('Content-Type', 'application/x-www-form-urlencoded;charset=UTF-8');
        xhr.onload = function () {
            let data = null;
            if (xhr.status === 200) {
                try { data = JSON.parse(xhr.responseText); } catch (_) {}
            }
            done(data);
        };
        xhr.onerror = xhr.ontimeout = function () { done(null); };
        try {
            xhr.send('q=' + encodeURIComponent(keyword));
        } catch (_) {
            done(null);
        }
        return xhr;
    }

    function message(text, state) {
        status.textContent = text;
        status.dataset.state = state || '';
    }

    function resetWords() {
        revision++;
        clearTimeout(timer);
        if (pending) pending.abort();
        pending = null;
        words.textContent = '';
    }

    function updateButton(retry) {
        submit.disabled = sending || composing || !input.value.trim();
        submit.textContent = sending ? '发送中' : retry ? '重试' : '搜索';
        words.hidden = sending;
    }

    function send(keyword) {
        if (!keyword || composing || sending) return;
        if (keyword === lastSent && Date.now() - lastSentAt < 700) return;
        resetWords();
        const sentRevision = revision;
        input.value = keyword;
        sending = true;
        updateButton();
        message('正在发送到电视…');
        post('/do_search?format=json', keyword, 5000, function (result) {
            sending = false;
            if (result && result.ok) {
                lastSent = keyword;
                lastSentAt = Date.now();
            }
            // 等待回执时可以继续输入，不用旧回执覆盖新词的提示。
            if (revision !== sentRevision) {
                updateButton();
                return;
            }
            if (result && result.ok) {
                updateButton();
                message('电视已收到「' + keyword + '」，可继续搜索', 'ok');
            } else {
                updateButton(true);
                message((result && result.error) || '未收到电视回执，请检查 Wi-Fi 后重试', 'error');
            }
        });
    }

    function changed() {
        resetWords();
        updateButton();
        message(hint);
        const keyword = input.value.trim();
        if (!keyword || composing) return;
        if (/https?:\/\//i.test(keyword)) {
            message('要直接播放链接，请使用上方的「链接投送」');
            return;
        }
        const requestRevision = revision;
        timer = setTimeout(function () {
            pending = post('/suggest', keyword, 3500, function (items) {
                if (revision !== requestRevision) return;
                pending = null;
                if (!Array.isArray(items) || !items.length) {
                    message('暂无建议，可直接搜索');
                    return;
                }
                message('点词条搜索，点「补全」继续输入');
                items.forEach(function (word) {
                    const button = document.createElement('button');
                    button.type = 'button';
                    button.textContent = word;
                    button.onclick = function () {
                        if (revision === requestRevision) send(word);
                    };
                    const complete = document.createElement('button');
                    complete.type = 'button';
                    complete.textContent = '补全';
                    complete.setAttribute('aria-label', '补全为' + word);
                    complete.onclick = function () {
                        if (revision !== requestRevision || composing || sending) return;
                        input.value = word;
                        input.focus();
                        input.setSelectionRange(word.length, word.length);
                        changed();
                    };
                    const row = document.createElement('div');
                    row.appendChild(button);
                    row.appendChild(complete);
                    words.appendChild(row);
                });
            });
        }, 200);
    }

    input.addEventListener('compositionstart', function () {
        composing = true;
        changed();
    });
    input.addEventListener('compositionend', function () {
        composing = false;
        // 有的软键盘没有 keydown，直接在组词结束时触发表单。
        suppressEnterUntil = Math.max(suppressEnterUntil, Date.now() + 60);
        changed();
    });
    input.addEventListener('input', function (event) {
        if (event.isComposing) resetWords();
        else changed();
    });
    input.addEventListener('keydown', function (event) {
        // 部分输入法会先结束组词，再把同一次回车传给表单。
        if ((event.key === 'Enter' || event.keyCode === 13) &&
                (composing || event.isComposing || event.keyCode === 229)) {
            suppressEnterUntil = Date.now() + 120;
        }
    });
    form.addEventListener('submit', function (event) {
        event.preventDefault();
        if (Date.now() >= suppressEnterUntil) send(input.value.trim());
    });
    updateButton();
})();
