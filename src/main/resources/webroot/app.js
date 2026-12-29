'use strict';
const $ = id => document.getElementById(id);
const api = '/api/v1/sessions';
const authApi = '/api/v1/auth';
const stages = { INIT:'初始化', DRAFTING:'起草中', CRITIQUING:'评审中', SYNTHESIZING:'合成中',
  GATE_CHECK:'收敛检查', AWAITING_HUMAN:'等待拍板', FINALIZED:'已定稿', ABORTED:'运行失败' };
const reasons = { MAX_ROUNDS:'达到轮次上限', TOKEN_LIMIT:'达到 Token 上限', REPEATED_DEFER:'同一字段连续两轮待决',
  VALUE_TRADEOFF:'需要权衡方案', SEVERITY_CONVERGED:'主要问题已收敛', LOW_DIFF:'改动低于阈值',
  OSCILLATION:'检测到版本震荡', HUMAN_FINALIZED:'人工定稿' };
const verdicts = { ACCEPT:'采纳', REJECT:'驳回', DEFER:'待决' };
const parts = { targetUserAndScenario:'目标用户与场景', coreAssumptions:'核心假设', solutionDesign:'解决方案',
  scopeBoundaries:'范围边界', keyRisksAndMitigations:'关键风险与应对' };
const lines = id => $(id).value.split('\n').map(line => line.trim()).filter(Boolean);
const done = status => status === 'FINALIZED' || status === 'ABORTED';
const tokens = s => s.usage.promptTokens + s.usage.completionTokens;
let current, summaries = [], listRequest = 0, noticeTimer, authEnabled = false, authenticated = true, loginRequired = false;

// Model and user strings always go through textContent, including ledger entries.
function node(tag, text, className) {
  const el = document.createElement(tag);
  el.textContent = text;
  if (className) el.className = className;
  return el;
}
function connection(text, color = 'green') {
  $('connection').textContent = text;
  $('connection').className = 'dot ' + color;
}
function report(message = '') {
  $('error').hidden = !message;
  $('error').textContent = message;
}
function notify(text) {
  clearTimeout(noticeTimer);
  $('notice').textContent = text;
  $('notice').hidden = false;
  noticeTimer = setTimeout(() => $('notice').hidden = true, 2400);
}
async function request(url, data) {
  if (loginRequired) { showLogin(); throw new Error('请先输入访问口令'); }
  const response = await fetch(url, data ? {method:'POST', headers:{'Content-Type':'application/json'}, body:JSON.stringify(data)} : {cache:'no-store'});
  if (response.status === 401) { showLogin(); throw new Error('需要访问口令'); }
  if (!response.ok) {
    const errors = {400:'请检查想法和高级参数',404:'会话不存在',409:'会话状态已改变，请确认最新状态',413:'输入超过 64 KiB'};
    throw new Error(errors[response.status] || `服务请求失败 (${response.status})`);
  }
  return response.json();
}
function updateLogout() {
  $('logout').hidden = !(authEnabled && authenticated);
}
function showLogin() {
  if (!authEnabled) return;
  loginRequired = true;
  authenticated = false;
  updateLogout();
  current?.source?.close();
  if (current) current.source = undefined;
  $('loginError').hidden = true;
  $('auth').hidden = false;
  $('token').focus();
}
function hideLogin() {
  loginRequired = false;
  $('auth').hidden = true;
}
async function checkAuthStatus() {
  const response = await fetch(authApi + '/status',{cache:'no-store'});
  if (!response.ok) throw new Error(`鉴权状态检查失败 (${response.status})`);
  return response.json();
}
async function initAuth() {
  try {
    const state = await checkAuthStatus();
    authEnabled = state.authEnabled === true;
    authenticated = !authEnabled || state.authenticated === true;
  } catch {
    authEnabled = false;
    authenticated = true;
  }
  updateLogout();
  if (authEnabled && !authenticated) { showLogin(); return; }
  hideLogin();
  loadHistory();
}
function drawHistory() {
  $('count').textContent = summaries.length;
  $('history').replaceChildren(...summaries.map(item => {
    const button = node('button', '', 'entry');
    button.setAttribute('aria-current', item.id === current?.id ? 'true' : 'false');
    button.title = item.title;
    const info = node('div','');
    info.append(node('span',stages[item.status],'dot ' + item.status),
      node('span',`第 ${item.round} 轮 · ${item.totalTokens.toLocaleString()} Token`));
    button.append(node('strong',item.title),info);
    button.onclick = () => selectSession(item.id);
    return button;
  }));
}
async function loadHistory() {
  const serial = ++listRequest;
  try {
    const items = await request(api);
    if (serial !== listRequest) return;
    summaries = items;
    drawHistory();
    if (!current) connection('服务在线');
  } catch (e) {
    if (serial === listRequest) { connection('连接异常','ABORTED'); report(e.message); }
  }
}
function sections(doc) {
  return Object.entries(parts).map(([key,title]) => {
    const value = doc[key];
    const items = key === 'keyRisksAndMitigations' ? value.map(r => `${r.risk}：${r.mitigation}`) : value;
    return [title,items];
  });
}
function displayVersion() {
  const doc = current.docs.find(d => d.version === Number($('version').value));
  current.visible = doc;
  $('document').hidden = !doc;
  $('blank').hidden = !!doc;
  $('copy').disabled = !doc;
  if (!doc) return;
  const article = $('document');
  article.replaceChildren(node('h3',doc.title),node('p',doc.oneLiner));
  for (const [title,items] of sections(doc)) {
    article.append(node('h4',title));
    if (Array.isArray(items)) {
      const ul = node('ul','');
      items.forEach(item => ul.append(node('li',item)));
      article.append(ul);
    } else article.append(node('p',items));
  }
}
$('version').onchange = () => {
  current.pinned = Number($('version').value) !== current.docs.at(-1).version;
  displayVersion();
};
$('copy').onclick = async () => {
  const doc = current.visible;
  const markdown = [`# ${doc.title}`,doc.oneLiner];
  for (const [title,items] of sections(doc)) {
    markdown.push(`## ${title}`,Array.isArray(items) ? items.map(item => '- ' + item).join('\n') : items);
  }
  const text = markdown.join('\n\n');
  try { await navigator.clipboard.writeText(text); }
  catch {
    const field = node('textarea',text);
    document.body.append(field);
    field.select();
    try { if (!document.execCommand('copy')) throw new Error(); }
    catch { notify('复制失败，请检查浏览器剪贴板权限'); return; }
    finally { field.remove(); }
  }
  notify(`已复制 v${doc.version} 的 Markdown`);
};
function renderReviews(s) {
  const rounds = [...s.history];
  if (current.live && current.live.round > rounds.length) rounds.push(current.live);
  $('flow').hidden = rounds.length > 0;
  const steps = {DRAFTING:[0],CRITIQUING:[1,2],SYNTHESIZING:[3]};
  document.querySelectorAll('.step').forEach((step,i) => step.classList.toggle('current',!!steps[s.status]?.includes(i)));
  const list = $('reviews');
  list.replaceChildren();
  for (const round of rounds.reverse()) {
    const note = round.decisions ? `改动 ${(100 * round.diffRatio).toFixed(1)}%` : '等待仲裁';
    const heading = node('h3',`第 ${round.round} 轮`);
    heading.append(node('small',note));
    list.append(heading);
    if (!round.reviews.length) list.append(node('p','本轮无评审意见。','review'));
    for (const item of round.reviews) {
      const review = node('div','','review');
      const tags = node('div','','tags');
      tags.append(node('span',item.role,item.role),node('span',item.severity,item.severity),
        node('small',parts[item.targetField] || item.targetField));
      review.append(tags,node('strong',item.claim),node('p',item.reasoning),node('p','建议：' + item.suggestedChange));
      const decision = round.decisions?.find(d => d.reviewId === item.id);
      if (decision) {
        const v = decision.verdict;
        review.append(node('b',`${verdicts[v]} · ${v}`,v),node('p',decision.rationale));
      }
      list.append(review);
    }
  }
  $('rejectCount').textContent = s.rejectedLedger.length;
  $('rejected').replaceChildren();
  if (!s.rejectedLedger.length) $('rejected').append(node('p','暂无驳回记录'));
  for (const item of s.rejectedLedger) {
    $('rejected').append(node('strong',`第 ${item.round} 轮 · ${parts[item.targetField] || item.targetField}`),
      node('p',item.rejectedClaim),node('p','理由：' + item.rationale));
  }
}
function render(s) {
  current.snapshot = s;
  const status = s.status;
  $('stage').className = 'dot ' + (done(status) || status === 'AWAITING_HUMAN' ? status : 'active');
  $('stage').textContent = stages[status];
  $('round').textContent = `${s.round} / ${s.config.maxRounds}`;
  $('tokens').textContent = tokens(s).toLocaleString();
  $('reason').textContent = reasons[s.terminationReason] || s.terminationReason || '';
  $('decision').hidden = status !== 'AWAITING_HUMAN';
  $('pending').replaceChildren(...s.deferredItems.map(item => node('p',`${item.severity} · ${item.claim} — ${item.suggestedChange}`)));
  current.docs = [...s.history.map(r => r.proposalSnapshot),s.currentProposal].filter(Boolean);
  const picker = $('version');
  picker.hidden = !current.docs.length;
  picker.replaceChildren(...current.docs.map(d => new Option(`v${d.version}`,d.version)));
  picker.value = current.pinned ? current.visible.version : s.currentProposal?.version;
  $('blankTitle').textContent = status === 'ABORTED' ? '未生成提案' : '正在起草方案…';
  $('blankText').textContent = s.rawIdea;
  displayVersion();
  renderReviews(s);
  const entry = summaries.find(item => item.id === s.id);
  if (entry && s.status !== 'INIT') {
    Object.assign(entry,{status,round:s.round,totalTokens:tokens(s),title:s.currentProposal?.title || entry.title});
    drawHistory();
  }
}
// Each selection owns its stream. Coalesce stage bursts without letting old responses overwrite new ones.
async function refresh(view) {
  if (view.busy) { view.again = true; return; }
  view.busy = true;
  try {
    do {
      view.again = false;
      const snapshot = await request(view.url);
      if (view !== current) return;
      render(snapshot);
      if (done(snapshot.status)) {
        view.source?.close();
        connection('服务在线');
        loadHistory();
        return;
      }
      if (!view.source) subscribe(view);
    } while (view.again);
  } catch (e) {
    if (view === current) {
      report('加载会话失败：' + e.message);
      if (view.again) queueMicrotask(() => refresh(view));
    }
  } finally { view.busy = false; }
}
function subscribe(view) {
  const source = view.source = new EventSource(view.url + '/events');
  source.onopen = () => { if (current === view) connection('实时连接'); };
  source.onerror = () => {
    if (current !== view) return;
    if (!authEnabled) { connection('重新连接中','DEFER'); return; }
    source.close();
    if (view.source === source) view.source = undefined;
    checkAuthStatus().then(state => {
      if (current !== view) return;
      if (state.authEnabled && !state.authenticated) { showLogin(); return; }
      connection('重新连接中','DEFER');
      setTimeout(() => { if (current === view && !view.source) subscribe(view); }, 1500);
    }).catch(() => { if (current === view) connection('重新连接中','DEFER'); });
  };
  for (const type of ['STAGE_CHANGED','REVIEWS_READY','ROUND_SYNTHESIZED','HUMAN_INPUT_REQUIRED','SESSION_FINALIZED','SESSION_FAILED']) {
    source.addEventListener(type,event => {
      if (current !== view) return;
      const data = JSON.parse(event.data);
      if (type === 'REVIEWS_READY') {
        view.live = {round:data.round,reviews:data.payload};
        if (view.snapshot) renderReviews(view.snapshot);
      }
      if (type === 'SESSION_FINALIZED' || type === 'SESSION_FAILED') source.close();
      if (type === 'HUMAN_INPUT_REQUIRED') loadHistory();
      refresh(view);
    });
  }
}
function selectSession(id, immediate = false) {
  current?.source?.close();
  current = {id,url:api + '/' + encodeURIComponent(id)};
  report();
  $('ledger').open = false;
  $('extra').value = '';
  $('decision').querySelectorAll('button').forEach(b => b.disabled = false);
  connection('服务在线');
  drawHistory();
  render({id,status:'INIT',round:0,config:{maxRounds:Number($('rounds').value)},usage:{promptTokens:0,completionTokens:0},
    history:[],rawIdea:'正在加载会话…',deferredItems:[],rejectedLedger:[]});
  if (immediate) subscribe(current);
  refresh(current);
  if (matchMedia('(max-width:700px)').matches) document.querySelector('main').scrollIntoView();
}
$('create').onsubmit = async event => {
  event.preventDefault();
  if ($('start').disabled) return;
  const rawIdea = $('idea').value.trim();
  if (!rawIdea) { $('idea').focus(); notify('请先输入想法'); return; }
  $('start').disabled = true;
  try {
    const result = await request(api,{rawIdea,humanConstraints:lines('constraints'),
      config:{maxRounds:Number($('rounds').value),maxTotalTokens:Number($('budget').value)}});
    selectSession(result.sessionId,true);
    loadHistory();
  } catch (e) { report(e.message); }
  finally { $('start').disabled = false; }
};
$('create').addEventListener('keydown', e => {
  if ((e.ctrlKey || e.metaKey) && e.key === 'Enter' && !e.isComposing) {
    e.preventDefault(); $('create').requestSubmit();
  }
});
if (!/Mac|iPhone|iPad/.test(navigator.platform)) $('shortcut').textContent = 'Ctrl ↵';
$('decision').onsubmit = async event => {
  event.preventDefault();
  const view = current;
  const buttons = $('decision').querySelectorAll('button');
  const finalizeNow = event.submitter?.value === 'finish';
  buttons.forEach(b => b.disabled = true);
  try {
    await request(view.url + '/resume',{newConstraints:lines('extra'),finalizeNow});
    if (current === view) selectSession(view.id,true);
    loadHistory();
  } catch (e) {
    if (current === view) { report(e.message); refresh(view); buttons.forEach(b => b.disabled = false); }
  }
};
window.addEventListener('pagehide', () => current?.source?.close());
window.addEventListener('pageshow', event => { if (event.persisted && current) selectSession(current.id); });
$('loginForm').onsubmit = async event => {
  event.preventDefault();
  if ($('loginSubmit').disabled) return;
  const token = $('token').value;
  if (!token) { $('token').focus(); return; }
  $('loginSubmit').disabled = true;
  $('loginError').hidden = true;
  try {
    const response = await fetch(authApi + '/login',{method:'POST', headers:{'Content-Type':'application/json'}, body:JSON.stringify({token})});
    if (!response.ok) {
      $('loginError').textContent = response.status === 401 ? '口令不正确' : `登录失败 (${response.status})`;
      $('loginError').hidden = false;
      $('token').select();
      return;
    }
    authenticated = true;
    $('token').value = '';
    hideLogin();
    updateLogout();
    if (current) selectSession(current.id);
    loadHistory();
  } catch {
    $('loginError').textContent = '无法连接服务';
    $('loginError').hidden = false;
  } finally { $('loginSubmit').disabled = false; }
};
$('logout').onclick = async () => {
  try { await fetch(authApi + '/logout',{method:'POST'}); } catch {}
  current?.source?.close();
  current = undefined;
  summaries = [];
  drawHistory();
  authenticated = false;
  connection('需要访问口令','DEFER');
  report();
  showLogin();
};
initAuth();
