import { execFileSync as run } from 'node:child_process';
import { createHash } from 'node:crypto';
import { readFileSync, writeFileSync, appendFileSync, mkdirSync, unlinkSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import assert from 'node:assert/strict';

const {env} = process;
const pkg = 'tv.bilibili.lite', product = 'BilibiliTV';
const signer = '61b5a473e7f65b3cf9c615163aecfb963345a93f8f00998787e1ecdaed3fca46';
const versionFile = 'AndroidManifest.xml';
const preview = product === 'LumaHub';
const path = 'dist';
const apkInput = 'build/aligned.apk';
const text = (cmd, args) => run(cmd, args, {encoding:'utf8', maxBuffer:8*1024*1024}).trim();
const sha = bytes => createHash('sha256').update(bytes).digest('hex');

export function version(source) {
  const code = Number(source.match(/(?:android:)?versionCode\s*=\s*["']?(\d+)/)?.[1]);
  const name = source.match(/(?:android:)?versionName\s*=\s*["']([^"']+)["']/)?.[1];
  assert.ok(Number.isSafeInteger(code) && code > 0 && code <= 2100000000, 'Invalid versionCode');
  assert.ok(name && name.length <= 80 && (preview ? /^\d+\.\d+\.\d+(?:-[0-9A-Za-z][0-9A-Za-z.-]{0,60})?$/
    : /^\d+\.\d+\.\d+$/).test(name), 'Invalid versionName');
  return {code, name};
}

export function bumped(before, after) {
  if (before.code === after.code && before.name === after.name) return false;
  assert.ok(after.code > before.code && before.name !== after.name, 'Increase both versionCode and versionName');
  const previous = before.name.split('-')[0].split('.').map(Number);
  const next = after.name.split('-')[0].split('.').map(Number);
  const pos = next.findIndex((n,i) => n !== previous[i]);
  assert.ok(pos === -1 ? preview && before.name.includes('-') : next[pos] > previous[pos], 'Version decreased');
  return true;
}

export function metadata(apkBytes, identity, notes) {
  assert.ok(apkBytes.length > 0 && apkBytes.length <= 128 * 1024 * 1024);
  return {schema:1, packageName:pkg, versionCode:identity.code, versionName:identity.name,
    apk:product + '-' + identity.name + '.apk', sha256:sha(apkBytes), size:apkBytes.length,
    notes:notes.slice(0, 1600)};
}

function plan(identity) {
  assert.equal(env.GITHUB_REF, 'refs/heads/main');
  let publish = env.GITHUB_EVENT_NAME === 'workflow_dispatch';
  if (!publish) {
    assert.equal(env.GITHUB_EVENT_NAME, 'push');
    assert.match(env.BEFORE, /^[0-9a-f]{40}$/);
    assert.ok(!/^0+$/.test(env.BEFORE), 'Run manually on initial import');
    const previous = text('git', ['show', env.BEFORE + ':' + versionFile]);
    publish = bumped(version(previous), identity);
  }
  appendFileSync(env.GITHUB_OUTPUT, 'publish=' + publish + '\n');
  console.log(product, identity, publish ? 'release requested' : 'build only');
}

function sign(identity) {
  const {TV_KEYSTORE_BASE64, TV_STORE_PASSWORD, ANDROID_HOME, RUNNER_TEMP} = env;
  assert.ok(TV_KEYSTORE_BASE64 && TV_STORE_PASSWORD, 'Missing TV_KEYSTORE_BASE64 or TV_STORE_PASSWORD. No release.');
  const tools = join(ANDROID_HOME,'build-tools','35.0.0');
  const key = join(RUNNER_TEMP, 'tv-' + process.pid + '.p12');
  const file = product + '-' + identity.name + '.apk';
  const signed = join(path, file);
  mkdirSync(path,{recursive:true});
  writeFileSync(key,Buffer.from(TV_KEYSTORE_BASE64, 'base64'),{mode:0o600,flag:'wx'});
  delete env.TV_KEYSTORE_BASE64;
  env.TV_STORE_PASSWORD = TV_STORE_PASSWORD.trimEnd();
  try {
    run(join(tools,'apksigner'),['sign','--ks',key,'--ks-key-alias','tvrelease',
      '--ks-pass','env:TV_STORE_PASSWORD','--key-pass','env:TV_STORE_PASSWORD',
      '--out',signed,apkInput],{stdio:'inherit'});
  } finally {
    delete env.TV_STORE_PASSWORD;
    unlinkSync(key);
  }
  const verified = text(join(tools,'apksigner'),['verify','--print-certs',signed]);
  const fingerprints = Array.from(verified.matchAll(/^Signer #\d+ certificate SHA-256 digest: ([0-9a-f]+)$/gmi), a => a[1].toLowerCase());
  assert.deepEqual(fingerprints, [signer], 'Wrong release certificate');
  run(join(tools,'zipalign'),['-c','-p','4',signed]);
  const info = text(join(tools,'aapt'),['dump','badging',signed]);
  assert.ok(info.startsWith("package: name='" + pkg + "' versionCode='" + identity.code + "' versionName='" + identity.name + "'"));
  assert.ok(Number(info.match(/targetSdkVersion:'(\d+)'/)?.[1]) >= 35 && info.includes('leanback-launchable-activity:'));
  const notes = readFileSync('.github/release-notes.txt','utf8').trim();
  const data = metadata(readFileSync(signed), identity, notes);
  writeFileSync(join(path, 'update.json'),JSON.stringify(data) + '\n');
  writeFileSync(signed + '.sha256', data.sha256 + '  ' + file + '\n');
  console.log('Verified', file, data.sha256);
}

function publish(identity) {
  const repo = env.GITHUB_REPOSITORY, tag = 'v' + identity.name;
  assert.equal(repo, 'benjamin1108/bilibili-tv');
  assert.equal(env.GITHUB_REF, 'refs/heads/main');
  const api = suffix => JSON.parse(text('gh',['api','repos/' + repo + '/' + suffix]));
  // Never replace an existing release, downgrade the feed, or publish an old workflow rerun.
  const main = api('branches/main').commit.sha;
  if (main !== env.GITHUB_SHA) {
    const latest = version(Buffer.from(api('contents/' + versionFile + '?ref=' + main).content, 'base64').toString());
    assert.deepEqual(latest, identity, 'Newer version already on main');
  }
  const list = api('releases?per_page=100');
  const previous = list.find(r => !r.draft && r.assets.some(a => a.name === 'update.json'));
  if (list.some(r => r.tag_name === tag)) {
    const release = list.find(r => r.tag_name === tag);
    assert.ok(!release.draft && release.assets.some(a=>a.name === 'update.json'), 'Existing or incomplete tag. Inspect manually.');
    console.log('Already published',tag);
    return;
  }
  if (previous) {
    const bytes = run('gh',['release','download',previous.tag_name,'--repo',repo,'--pattern','update.json','--output','-']);
    const old = JSON.parse(bytes);
    assert.equal(old.packageName, pkg);
    assert.ok(bumped({code:old.versionCode,name:old.versionName},identity));
  }
  const existingTag = text('gh',['api','repos/' + repo + '/git/matching-refs/tags/' + tag,'--jq','.[].ref']);
  assert.ok(!existingTag.split('\n').includes('refs/tags/' + tag), 'Tag already exists');
  const apk = join(path,product + '-' + identity.name + '.apk');
  const flags = identity.name.includes('-') ? ['--prerelease'] : ['--latest'];
  run('gh',['release','create',tag,'--repo',repo,'--target',env.GITHUB_SHA,
    '--title',product + ' ' + identity.name, '--notes-file','.github/release-notes.txt',
    ...flags,apk,apk+'.sha256',join(path,'update.json')],{stdio:'inherit'});
}

if (resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const identity = version(readFileSync(versionFile,'utf8'));
  const command = {plan,sign,publish}[process.argv[2]];
  assert.equal(typeof command,'function');
  command(identity);
}
