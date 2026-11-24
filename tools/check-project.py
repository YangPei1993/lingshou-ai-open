#!/usr/bin/env python3
"""V5 structural/privacy checks (not a substitute for Android SDK build)."""
from pathlib import Path
import xml.etree.ElementTree as ET
root = Path(__file__).resolve().parents[1]
ns = '{http://schemas.android.com/apk/res/android}'
xmls = list(root.glob('**/src/main/**/*.xml'))
for path in xmls:
    ET.parse(path)
manifest = ET.parse(root / 'app/src/main/AndroidManifest.xml').getroot()
permissions = {p.attrib[ns+'name'] for p in manifest.findall('uses-permission')}
assert {'android.permission.FOREGROUND_SERVICE_SPECIAL_USE','android.permission.WAKE_LOCK','android.permission.INTERNET'} <= permissions
assert 'android.permission.REQUEST_INSTALL_PACKAGES' not in permissions
assert 'android.permission.QUERY_ALL_PACKAGES' not in permissions
assert 'android.permission.READ_EXTERNAL_STORAGE' not in permissions
app = manifest.find('application')
assert app.attrib[ns+'allowBackup'] == 'false'
assert app.attrib[ns+'usesCleartextTraffic'] == 'false'
services = {s.attrib[ns+'name']: s for s in app.findall('service')}
assert services['.ExplorerService'].attrib[ns+'permission'] == 'android.permission.BIND_ACCESSIBILITY_SERVICE'
assert services['.RunService'].attrib[ns+'exported'] == 'false'
assert services['.RunService'].attrib[ns+'foregroundServiceType'] == 'specialUse'
accessibility = ET.parse(root / 'app/src/main/res/xml/accessibility_service_config.xml').getroot()
assert accessibility.attrib[ns+'canTakeScreenshot'] == 'true'
assert accessibility.attrib[ns+'canPerformGestures'] == 'true'
assert (root / 'app/src/main/java/com/lingshou/ai/SecretStore.kt').exists()
assert (root / 'app/src/main/java/com/lingshou/ai/VisionClient.kt').exists()
assert (root / 'app/src/main/java/com/lingshou/ai/VisionPipeline.kt').exists()
for component in ['VisionProtocol', 'RuleRouting', 'RequestGuard']:
    assert (root / f'app/src/main/java/com/lingshou/ai/{component}.kt').exists()
secret = (root / 'app/src/main/java/com/lingshou/ai/SecretStore.kt').read_text()
assert 'AndroidKeyStore' in secret and 'AES/GCM/NoPadding' in secret
checkpoint = (root / 'core/src/main/kotlin/com/lingshou/ai/core/CheckpointCodec.kt').read_text()
assert 'api_key' not in checkpoint and 'getKey(' not in checkpoint
client = (root / 'app/src/main/java/com/lingshou/ai/VisionClient.kt').read_text()
wire = (root / 'app/src/main/java/com/lingshou/ai/ModelWire.kt').read_text()
# 认证头由共用协议层生成；检查真实调用链，兼容 OpenAI/Anthropic 的不同头名。
assert 'HttpsURLConnection' in client and 'ModelWire.headers(config.aiEndpoint, secret)' in client
assert '"Authorization" to "Bearer $key"' in wire and '"x-api-key" to key' in wire
# 设置界面：SettingsActivity（模型、Key、权限、速度）+ ModelSettings（保存）+ TestToolsActivity（规则、白名单、时长、报告）。
assert not (root / 'app/src/main/java/com/lingshou/ai/MainActivity.kt').exists(), 'legacy MainActivity settings screen must stay removed'
ui = ''.join((root / f'app/src/main/java/com/lingshou/ai/{n}.kt').read_text() for n in ['SettingsActivity', 'ModelSettings', 'TestToolsActivity'])
for value in ['rulesText','ruleWaitTimeoutMs','SecretStore','aiMinIntervalMs','aiTimeoutMs','aiMaxRequests','tickMs','durationMinutes','maxSteps','targetPackage','maxCachedFrames','visionGesturesEnabled','cloudConsent']:
    assert value in ui, value
# 仪器测试使用 AndroidX Test（JUnit 4），不再使用已废弃的 android.test 框架。
gradle_app = (root / 'app/build.gradle.kts').read_text()
assert 'androidx.test.runner.AndroidJUnitRunner' in gradle_app and 'android.test.runner' not in gradle_app
for test in (root / 'app/src/androidTest').rglob('*.kt'):
    text = test.read_text()
    assert 'android.test.' not in text and 'junit.framework' not in text, test.name
for module in ['core','app','sandbox']:
    assert (root / module / 'build.gradle.kts').is_file()
print(f'PASS: {len(xmls)} Android XML manifests/resources parsed and privacy/permission contracts checked.')
print('PASS: settings, encrypted key store, camera/gesture declarations, model and cache modules present.')
print('NOT CHECKED: Android symbol linking, actual HTTP provider compatibility, Gradle build, APK install, two-hour device run.')
