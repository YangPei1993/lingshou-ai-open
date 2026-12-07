"use strict";

const canvas = document.querySelector("#stage");
const ctx = canvas.getContext("2d", { alpha: false });
const play = document.querySelector("#play");
const statusText = document.querySelector("#status");
const chapterButtons = [...document.querySelectorAll("[data-chapter]")];
const duration = 16;
const chapters = [
  { time: 0, label: "写下目标", title: ["手机里的信息，", "整理成一份清单。"], lines: ["选一个应用，说清楚想要的结果。", "示例：从露营笔记整理新手装备清单。"] },
  { time: 3.4, label: "确认范围", title: ["先确认，再开始。"], lines: ["仅在本次同意的应用内执行。", "演示选择仅文本，不外发截图。"] },
  { time: 6.8, label: "查看执行", title: ["每一步，", "都有状态。"], lines: ["浏览模拟笔记，提取装备信息。", "悬浮条显示运行状态，可暂停或停止。"] },
  { time: 12.4, label: "查看结果", title: ["做完了，", "回到会话看结果。"], lines: ["完成后返回一份可复制的清单。", "示例内容由本动画构造。"] }
];

const palette = {
  ink: "#231b42", muted: "#5c5674", faint: "#756e8a", violet: "#5b41ba",
  lavender: "#eee9fb", line: "#e8e2f2", paper: "#fdfbff", white: "#ffffff",
  green: "#24725d", coral: "#a53752", blush: "#f9e6eb", note: "#fdfaf7"
};
const fontFamily = 'system-ui,"PingFang SC","Microsoft YaHei",sans-serif';
let currentTime = 0;
let playing = false;
let frameId = 0;
let previousFrame = 0;
let currentChapter = -1;
let portrait = false;

function round(x, y, width, height, radius, fill, stroke) {
  ctx.beginPath();
  ctx.roundRect(x, y, width, height, radius);
  if (fill) { ctx.fillStyle = fill; ctx.fill(); }
  if (stroke) { ctx.strokeStyle = stroke; ctx.lineWidth = 1; ctx.stroke(); }
}

function words(value, x, y, size, color = palette.ink, weight = 500, align = "left") {
  ctx.font = `${weight} ${size}px ${fontFamily}`;
  ctx.textAlign = align;
  ctx.textBaseline = "top";
  ctx.fillStyle = color;
  ctx.fillText(value, x, y);
}

function circle(x, y, radius, fill) {
  ctx.beginPath(); ctx.arc(x, y, radius, 0, 2 * Math.PI); ctx.fillStyle = fill; ctx.fill();
}

function icon(points, color = palette.ink, width = 1.6) {
  ctx.beginPath();
  points.forEach(([x, y], index) => index === 0 ? ctx.moveTo(x, y) : ctx.lineTo(x, y));
  ctx.strokeStyle = color; ctx.lineWidth = width; ctx.lineCap = "round"; ctx.lineJoin = "round"; ctx.stroke();
}

function chip(value, x, y, width, fill = palette.lavender, color = palette.violet, outline) {
  round(x, y, width, 25, 13, fill, outline);
  words(value, x + width / 2, y + 6, 11, color, 680, "center");
}

function phone(x, y, zoom, contents) {
  ctx.save();
  ctx.translate(x, y); ctx.scale(zoom, zoom);
  ctx.shadowColor = "#2c1b5d36"; ctx.shadowBlur = 23; ctx.shadowOffsetY = 10;
  round(0, 0, 282, 513, 31, "#28203e");
  ctx.shadowColor = "transparent";
  ctx.save();
  ctx.beginPath(); ctx.roundRect(5, 5, 272, 503, 26); ctx.clip();
  round(5, 5, 272, 503, 26, palette.paper);
  contents();
  ctx.restore();
  round(112, 499, 58, 3, 2, "#332d47");
  ctx.restore();
}

function systemBar() {
  words("9:41", 21, 16, 11, palette.ink, 680);
  circle(141, 20, 4, "#29233c");
  icon([[220, 25], [220, 22], [223, 22], [223, 20], [226, 20], [226, 18]], palette.ink);
  round(244, 18, 17, 8, 2, null, palette.ink);
  round(246, 20, 12, 4, 1, palette.ink);
}

function composer(lines, busy = false) {
  round(17, 377, 248, 112, 19, "#f0ebfa");
  lines.forEach((line, index) => words(line, 29, 393 + index * 20, 13, busy ? palette.muted : palette.ink, busy ? 500 : 620));
  chip("小红书风格示例", 27, 451, 100, "#ffffff");
  chip("助手", 134, 451, 48, "#ffffff", palette.muted);
  circle(238, 461, 16, busy ? "#c0b8d7" : palette.violet);
  icon([[232, 464], [245, 456], [232, 456], [237, 459], [232, 464]], palette.white, 1.4);
}

function dialog(time) {
  round(5, 5, 272, 503, 26, "#21113855");
  round(21, 133, 240, 249, 20, palette.white);
  words("开始前确认", 38, 155, 19, palette.ink, 740);
  words("目标应用：小红书风格示例", 38, 193, 13, palette.ink, 650);
  words("发送目标与必要的界面文字，", 38, 225, 12, palette.muted);
  words("给用户已配置的模型服务。", 38, 244, 12, palette.muted);
  chip("仅文本 · 不附带截图", 38, 273, 132);
  words("取消", 118, 336, 12, palette.muted, 600);
  chip("同意并开始", 152, 328, 91, palette.violet, palette.white);
  tap(199, 341, time, 6.4, palette.violet);
}

function chat(time, chapter) {
  systemBar();
  [57, 62, 67].forEach(y => icon([[22, y], [33, y]], palette.ink, 1.5));
  words("灵手 AI", 46, 51, 18, palette.ink, 760);
  icon([[237, 65], [247, 55], [251, 59], [241, 69], [237, 69], [237, 65]], palette.violet);
  if (chapter <= 1) {
    words("下午好", 141, 152, 27, palette.ink, 700, "center");
    words("想让我在手机上帮你做什么？", 141, 199, 14, palette.muted, 500, "center");
    words("任务的执行过程和结果会显示在这里。", 141, 232, 11, palette.faint, 500, "center");
    const count = Math.min(14, Math.max(2, Math.floor((time + 0.4) * 7)));
    const top = "看看露营笔记，帮我整理".slice(0, count);
    const bottom = "一份新手装备清单。".slice(0, Math.max(0, Math.floor((time - 1.15) * 12)));
    composer(chapter === 1 ? ["看看露营笔记，帮我整理", "一份新手装备清单。"] : [top, bottom]);
    if (chapter === 0) tap(238, 461, time, 3.05, palette.violet);
    if (chapter === 1) dialog(time);
    return;
  }
  round(52, 88, 211, 63, [17, 17, 5, 17], palette.violet);
  words("看看露营笔记，帮我整理", 66, 101, 13, palette.white, 590);
  words("一份新手装备清单。", 66, 122, 13, palette.white, 590);
  const done = chapter === 3;
  round(17, 170, 248, done ? 71 : 163, 18, "#f1ecf9");
  circle(32, 189, 4, done ? palette.green : palette.violet);
  words(done ? "已完成" : "正在进行", 43, 181, 13, done ? palette.green : palette.violet, 750);
  words(done ? "示例笔记 · 3 步" : "示例笔记", 122, 182, 11, palette.muted);
  if (done) {
    words("已读取并整理示例笔记", 30, 210, 12, palette.muted);
    round(17, 255, 248, 109, 16, "#e9e3f8");
    words("露营装备清单", 29, 270, 15, palette.ink, 750);
    words("01  双层帐篷、地垫", 30, 298, 12, palette.ink);
    words("02  睡袋、防潮垫", 30, 319, 12, palette.ink);
    words("03  头灯和备用电池", 30, 340, 12, palette.ink);
    chip("复制", 19, 380, 52, "#fff", palette.violet, "#dad3ea");
    chip("继续追问", 78, 380, 74, "#fff", palette.violet, "#dad3ea");
    round(17, 443, 248, 44, 16, palette.lavender);
    words("还想让我做什么？", 28, 457, 12, palette.muted);
  } else {
    const step = time < 8.8 ? "打开目标应用" : time < 10.2 ? "找到新手露营笔记" : "正在提取装备信息";
    round(30, 207, 219, 4, 2, "#ded6f3");
    round(30 + ((time * 46) % 144), 207, 62, 4, 2, "#7458d0");
    words(step, 30, 224, 13, palette.ink, 650);
    words("⌄  查看实时画面", 30, 258, 12, palette.violet, 610);
    chip("暂停", 138, 295, 47, "#e5dcfa");
    chip("停止", 194, 295, 54, "#fff", palette.coral, "#decddd");
    composer(["正在执行中…"], true);
  }
}

function sceneArt(x, y, width, height, variant) {
  ctx.save();
  ctx.beginPath(); ctx.roundRect(x, y, width, height, 9); ctx.clip();
  ctx.translate(x, y); ctx.scale(width / 240, height / 116);
  const sky = ctx.createLinearGradient(0, 0, 0, 116);
  const colors = variant === 0 ? ["#6e8f88", "#ebc191", "#2d6049", "#638065"] :
    variant === 1 ? ["#7b7598", "#e5b3ac", "#514a70", "#965e68"] : ["#87a7a0", "#e9cf9c", "#354f4f", "#85916e"];
  sky.addColorStop(0, colors[0]); sky.addColorStop(1, colors[1]);
  ctx.fillStyle = sky; ctx.fillRect(0, 0, 240, 116);
  circle(176, 27, 14, "#ffe1a8");
  const ridge = (points, fill) => {
    ctx.beginPath(); points.forEach(([xPos, yPos], index) => index === 0 ? ctx.moveTo(xPos, yPos) : ctx.lineTo(xPos, yPos));
    ctx.closePath(); ctx.fillStyle = fill; ctx.fill();
  };
  ridge([[0, 65], [50, 32], [97, 68], [143, 45], [240, 78], [240, 116], [0, 116]], colors[3]);
  ridge([[0, 85], [68, 58], [124, 90], [190, 60], [240, 85], [240, 116], [0, 116]], colors[2]);
  for (let tree = 0; tree < 8; tree++) {
    const xPos = tree * 33 + (variant * 9);
    const top = 71 + (tree % 3) * 5;
    ridge([[xPos - 11, top + 27], [xPos, top], [xPos + 11, top + 27]], "#183a35");
  }
  if (variant !== 1) {
    ridge([[77, 102], [112, 65], [153, 104]], "#f8be78");
    ridge([[112, 65], [154, 78], [177, 104], [153, 104]], "#cf8357");
    ridge([[100, 103], [113, 82], [129, 103]], "#584b48");
  } else {
    for (let light = 0; light < 6; light++) circle(99 + light * 9, 90 - Math.sin(light) * 5, 2, "#ffe5a6");
    circle(130, 105, 6, "#f3b564");
  }
  ctx.restore();
}

function notes(time, chapter) {
  round(5, 5, 272, 503, 26, palette.note);
  systemBar();
  words("‹", 21, 53, 22, palette.muted, 520);
  round(42, 49, 204, 27, 13, "#f3eeeb");
  words("⌕  新手露营", 54, 55, 13, "#55444e", 650);
  words("笔记", 36, 92, 14, palette.coral, 750);
  words("地点", 95, 93, 13, "#746570");
  words("装备", 153, 93, 13, "#746570");
  words("推荐", 212, 93, 13, "#746570");
  round(35, 113, 25, 2, 1, "#ca5266");
  const detail = time >= 9.9;
  if (detail) {
    sceneArt(17, 127, 248, 138, 0);
    words("第一次露营，东西不用太多", 22, 281, 15, "#312832", 760);
    words("先带好三样：", 22, 311, 12, "#5f5158");
    words("① 双层帐篷、地垫", 22, 334, 13, "#392f37", 620);
    words("② 睡袋、防潮垫", 22, 357, 13, "#392f37", 620);
    words("③ 头灯和备用电池", 22, 380, 13, "#392f37", 620);
  } else {
    const rowShift = chapter === 2 ? Math.min(24, Math.max(0, (time - 7.45) * 42)) : 0;
    ctx.save(); ctx.beginPath(); ctx.rect(16, 119, 251, 324); ctx.clip();
    for (const [index, title, variant] of [[0, "第一次露营带什么", 0], [1, "营地照明别漏带", 1], [2, "周末轻装清单", 2], [3, "帐篷怎么选？", 0]]) {
      const left = index % 2 ? 146 : 17;
      const top = 127 + Math.floor(index / 2) * 153 - rowShift;
      round(left, top, 119, 143, 9, "#fff", "#eee6e4");
      sceneArt(left + 1, top + 1, 117, 95, variant);
      words(title, left + 7, top + 104, 11, "#392f37", 720);
      words("原创示例", left + 7, top + 123, 9, "#77656d");
    }
    ctx.restore();
    if (chapter === 2) tap(74, 189, time, 9.6, palette.coral);
  }
  if (chapter === 2) {
    round(93, 446, 169, 38, 18, "#fff", "#e2dbe8");
    circle(105, 465, 4, palette.green);
    words("运行中", 114, 459, 11, palette.ink, 700);
    words("暂停", 180, 459, 11, palette.violet, 650);
    words("停止", 224, 459, 11, palette.coral, 700);
  } else {
    words("模拟素材", 141, 463, 11, "#77656d", 500, "center");
  }
}

function tap(x, y, time, start, color) {
  const age = time - start;
  if (age < 0 || age > 0.65) return;
  ctx.save();
  ctx.globalAlpha = (1 - age / 0.65) * 0.83;
  circle(x, y, 5, color);
  ctx.beginPath(); ctx.arc(x, y, 9 + age * 28, 0, Math.PI * 2);
  ctx.strokeStyle = color; ctx.lineWidth = 2; ctx.stroke();
  ctx.restore();
}

function phase(time) {
  return chapters.findLastIndex(chapter => time >= chapter.time);
}

function paint(time, compact = portrait) {
  const chapter = phase(time);
  const step = chapters[chapter];
  ctx.setTransform(canvas.width / (compact ? 420 : 1200), 0, 0, canvas.height / (compact ? 685 : 636), 0, 0);
  const width = compact ? 420 : 1200;
  const height = compact ? 685 : 636;
  const backdrop = ctx.createLinearGradient(0, 0, width, height);
  backdrop.addColorStop(0, "#f9f4ef"); backdrop.addColorStop(1, "#e9e1f7");
  ctx.fillStyle = backdrop; ctx.fillRect(0, 0, width, height);
  if (compact) {
    words(`0${chapter + 1} / 04  ·  ${step.label}`, 22, 21, 13, palette.violet, 730);
    words(step.title.join(""), 21, 52, 23, palette.ink, 750);
    words(step.lines[0], 23, 88, 13, palette.muted);
    const showingNotes = chapter === 2 && time >= 8.9;
    phone(69, 137, 1, () => showingNotes ? notes(time, chapter) : chat(time, chapter));
    words(showingNotes ? "小红书风格 · 原创构造界面" : "灵手 AI · 会话界面示意", 210, 660, 11, palette.muted, 630, "center");
  } else {
    const halo = ctx.createRadialGradient(931, 298, 20, 931, 298, 460);
    halo.addColorStop(0, "#ffffffa8"); halo.addColorStop(1, "#ffffff00");
    ctx.fillStyle = halo; ctx.fillRect(410, 0, 790, height);
    words("灵手 AI  /  手机任务演示", 48, 63, 16, palette.violet, 720);
    words(`0${chapter + 1} / 04  ·  ${step.label}`, 48, 158, 15, palette.violet, 720);
    step.title.forEach((line, index) => words(line, 45, 203 + 57 * index, 42, palette.ink, 790));
    step.lines.forEach((line, index) => words(line, 49, 346 + 29 * index, 17, palette.muted));
    const label = chapter === 3 ? "任务已完成" : chapter === 2 ? "任务运行中" : "示例任务：整理露营装备";
    round(49, 448, 241, 47, 14, "#ffffff8c", "#ded5ef");
    circle(68, 471, 4, chapter === 3 ? palette.green : palette.violet);
    words(label, 82, 461, 15, palette.ink, 670);
    words("灵手 AI · 会话", 527, 43, 15, palette.ink, 730, "center");
    words("小红书风格 · 模拟界面", 906, 43, 15, palette.coral, 740, "center");
    phone(387, 73, 0.99, () => chat(time, chapter));
    phone(766, 73, 0.99, () => notes(time, chapter));
    circle(716, 317, 18, "#fbf8ff");
    icon([[709, 317], [723, 317], [718, 313], [723, 317], [718, 321]], "#8b73c0", 1.5);
    words("界面示意 · 合成内容 · 非实录", 48, 565, 13, palette.muted, 610);
  }
  round(0, height - 3, width, 3, 0, "#ded5ed");
  round(0, height - 3, width * time / duration, 3, 0, palette.violet);
}

function render() {
  paint(currentTime);
  const chapter = phase(currentTime);
  if (chapter !== currentChapter) {
    chapterButtons.forEach((button, index) => {
      if (index === chapter) button.setAttribute("aria-current", "step");
      else button.removeAttribute("aria-current");
    });
    statusText.textContent = `第 ${chapter + 1} 步：${chapters[chapter].label}`;
    currentChapter = chapter;
  }
  play.textContent = playing ? "暂停" : currentTime >= duration ? "重播" : "播放";
}

function tick(now) {
  if (!playing) return;
  if (previousFrame) currentTime = Math.min(duration, currentTime + Math.min(0.15, (now - previousFrame) / 1000));
  previousFrame = now;
  if (currentTime >= duration) playing = false;
  render();
  if (playing) frameId = requestAnimationFrame(tick);
}

function setPlaying(shouldPlay) {
  cancelAnimationFrame(frameId);
  if (shouldPlay && currentTime >= duration) currentTime = 0;
  playing = shouldPlay;
  previousFrame = 0;
  render();
  if (playing) frameId = requestAnimationFrame(tick);
}

function sizeCanvas() {
  portrait = matchMedia("(max-width: 690px)").matches;
  const density = Math.min(devicePixelRatio, 2);
  canvas.width = Math.round((portrait ? 420 : 1200) * density);
  canvas.height = Math.round((portrait ? 685 : 636) * density);
  render();
}

play.addEventListener("click", () => setPlaying(!playing));
chapterButtons.forEach((button, index) => button.addEventListener("click", () => {
  currentTime = chapters[index].time + (index === 2 ? 1.4 : 0.05);
  setPlaying(false);
}));
const viewport = matchMedia("(max-width: 690px)");
viewport.addEventListener("change", sizeCanvas);
document.addEventListener("visibilitychange", () => { previousFrame = 0; });
const still = new URLSearchParams(location.search).get("t");
if (still !== null && Number.isFinite(Number(still))) currentTime = Math.min(duration, Math.max(0, Number(still)));
sizeCanvas();
if (still === null && !matchMedia("(prefers-reduced-motion: reduce)").matches) setPlaying(true);
