import {test} from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {version, bumped, metadata} from './release.mjs';

test('version source is valid and updates are monotonic', () => {
  const v = version(readFileSync('AndroidManifest.xml','utf8'));
  assert.equal(bumped(v,v),false);
  assert.throws(() => bumped(v,{...v,code:v.code+1}));
  assert.throws(() => bumped(v,{code:v.code-1,name:'9.9.9'}));
  assert.throws(() => bumped(v,{code:v.code+1,name:'0.0.1'}));
  assert.ok(bumped({code:1,name:'1.2.9'},{code:2,name:'1.2.10'}));
  assert.throws(() => version('versionCode = 12 versionName = "x/../"'));
});
test('published manifest binds the exact signed APK to the app', () => {
  const data = metadata(Buffer.from('abc'),{name:'1.2.3',code:1203},'changes');
  assert.equal(data.schema,1);
  assert.equal(data.packageName,'tv.bilibili.lite');
  assert.equal(data.apk,'BilibiliTV-1.2.3.apk');
  assert.equal(data.size,3);
  assert.equal(data.sha256,'ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad');
  assert.throws(() => metadata(Buffer.alloc(0),{name:'1.2.3',code:1},''));
});
