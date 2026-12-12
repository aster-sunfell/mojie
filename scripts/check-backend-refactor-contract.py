"""Compare two backend JARs against an isolated PostgreSQL test database. No real model requests.

Requires MOJIE_TEST_JDBC_URL, MOJIE_TEST_DB_USER and MOJIE_TEST_DB_PASSWORD.
Starts local API fixtures on 18083/18084, captures normalized responses and drops its schemas.
"""
import base64
import tempfile
import os, json, re, time, uuid, threading, subprocess, urllib.request, urllib.error, urllib.parse, pathlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

class Provider(BaseHTTPRequestHandler):

    def log_message(self, *a):
        pass

    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers['Content-Length'])))
        blocks = [block for message in body['messages'] for block in message['content']
                  if isinstance(block, dict)]
        stop = 'end_turn'
        if not body.get('tools'):
            content = [{'type': 'text', 'text': '只读核查'}]
        elif any(block.get('type') == 'tool_result' for block in blocks):
            content = [{'type': 'text', 'text': '已完整读取目标章节；只读核查结束。'}]
        else:
            instruction = ' '.join(block.get('text', '') for block in blocks)
            chapter = re.search(r'只读核查 ([0-9a-f-]{36})', instruction)[1]
            content = [{'type': 'tool_use', 'id': 'contract-read', 'name': 'read_chapter', 'input': {'chapterId': chapter}}]
            stop = 'tool_use'
        message = {'id': 'contract-message', 'type': 'message', 'role': 'assistant', 'model': body['model'],
                   'content': content, 'stop_reason': stop, 'stop_sequence': None,
                   'usage': {'input_tokens': 20, 'output_tokens': 20}}
        self.send_response(200)
        if body.get('stream'):
            block, = content
            if block['type'] == 'tool_use':
                start, delta = dict(block, input={}), {'type': 'input_json_delta', 'partial_json': json.dumps(block['input'])}
            else:
                start, delta = dict(block, text=''), {'type': 'text_delta', 'text': block['text']}
            events = [
                {'type': 'message_start', 'message': dict(message, content=[], stop_reason=None,
                                                          usage={'input_tokens': 20, 'output_tokens': 0})},
                {'type': 'content_block_start', 'index': 0, 'content_block': start},
                {'type': 'content_block_delta', 'index': 0, 'delta': delta},
                {'type': 'content_block_stop', 'index': 0},
                {'type': 'message_delta', 'delta': {'stop_reason': stop, 'stop_sequence': None}, 'usage': {'output_tokens': 20}},
                {'type': 'message_stop'}]
            reply = ''.join(f"event: {e['type']}\ndata: {json.dumps(e)}\n\n" for e in events).encode()
            self.send_header('Content-Type', 'text/event-stream')
        else:
            reply = json.dumps(message).encode()
            self.send_header('Content-Type', 'application/json')
        self.send_header('Content-Length', str(len(reply)))
        self.send_header('Connection', 'close')
        self.end_headers()
        self.wfile.write(reply)
        self.close_connection = True
provider = ThreadingHTTPServer(('127.0.0.1', 0), Provider)
threading.Thread(target=provider.serve_forever, daemon=True).start()
import argparse
parser = argparse.ArgumentParser(description='Compare baseline and refactored HTTP/SSE contracts using isolated schemas and a local model.')
parser.add_argument('--baseline-jar', required=True, type=pathlib.Path)
parser.add_argument('--candidate-jar', type=pathlib.Path, default=pathlib.Path(__file__).resolve().parents[1] / 'backend/target/mojie-agent-core-0.1.0-SNAPSHOT-exec.jar')
parser.add_argument('--output', required=True, type=pathlib.Path)
parser.add_argument('--postgres-container', default='deploy-postgres-1')
args = parser.parse_args()
url = os.environ.get('MOJIE_TEST_JDBC_URL', '')
database = urllib.parse.urlsplit(url.removeprefix('jdbc:')).path.strip('/')
if database in {'', 'mojie', 'postgres'} or not re.fullmatch('[a-zA-Z0-9_]+', database):
    parser.error('MOJIE_TEST_JDBC_URL must name a dedicated disposable PostgreSQL database')
for jar in [args.baseline_jar, args.candidate_jar]:
    if not jar.is_file():
        parser.error('Executable JAR not found: ' + str(jar))
if args.output.exists():
    parser.error('Output already exists; choose a new evidence file')
storage = tempfile.TemporaryDirectory(prefix="mojie-contract-")
procs = []
schemas = []
fixtures = {}
errors = []

def sql(command):
    subprocess.run(['docker', 'exec', args.postgres_container, 'psql', '-U', os.environ['MOJIE_TEST_DB_USER'], '-d', database, '-c', command], stdout=subprocess.DEVNULL, stderr=subprocess.PIPE, check=True)

def scenario(name, port, jar):
    schema = 'mojie_contract_' + uuid.uuid4().hex
    schemas.append(schema)
    sql('CREATE SCHEMA ' + schema)
    work = pathlib.Path(storage.name) / name
    work.mkdir(mode=0o700)
    key = work / 'provider.keys'
    key.write_bytes(b'1=' + base64.b64encode(os.urandom(32)))
    key.chmod(0o600)
    provider_origin = 'http://127.0.0.1:' + str(provider.server_port)
    jdbc = url + ('&' if '?' in url else '?') + 'currentSchema=' + schema
    env = dict(os.environ, MOJIE_DB_URL=jdbc,
               MOJIE_DB_USER=os.environ['MOJIE_TEST_DB_USER'], MOJIE_DB_PASSWORD=os.environ['MOJIE_TEST_DB_PASSWORD'],
               MOJIE_PORT=str(port), MOJIE_PROVIDER_KEY_FILE=str(key), MOJIE_PROVIDER_ALLOWED_ORIGINS=provider_origin,
               MOJIE_SESSION_SECURE='false', MOJIE_DEV_TRACE='true', MOJIE_DEV_TRACE_TOKEN=uuid.uuid4().hex)
    log = open('/tmp/mojie-http-' + name + '.log', 'w')
    proc = subprocess.Popen(['java', '-jar', jar], env=env, stdout=log, stderr=subprocess.STDOUT)
    procs.append(proc)
    base = 'http://127.0.0.1:' + str(port) + '/api/v1'
    observed = {}
    session_headers = {'X-Mojie-Request': '1'}

    def request(method, path, body=None, headers=None):
        req = urllib.request.Request(base + urllib.parse.quote(path, safe='/?=&:%'), None if body is None else json.dumps(body, ensure_ascii=False).encode(), method=method, headers={'Content-Type': 'application/json', **session_headers, **(headers or {})})
        try:
            r = urllib.request.urlopen(req, timeout=15)
        except urllib.error.HTTPError as error:
            r = error
        payload = r.read()
        return {'status': r.status, 'body': json.loads(payload) if payload else None}

    def capture(label, method, path, body=None, headers=None):
        value = request(method, path, body, headers)
        observed[label] = value
        return (value.get('body') or {}).get('data')
    for attempt in range(300):
        if proc.poll() is not None:
            raise RuntimeError(name + ' backend exited; see its log')
        try:
            if request('GET', '/health')['body']['data']['status'] == 'UP':
                break
        except Exception:
            pass
        time.sleep(0.1)
    else:
        raise RuntimeError(name + ' backend failed readiness')
    classes = pathlib.Path(__file__).resolve().parents[1] / 'backend/target/test-classes'
    session = work / 'session.json'
    subprocess.run(['java', '-Dloader.main=com.mojie.support.BrowserTestAccount', '-Dloader.path=' + str(classes),
                    '-cp', jar, 'org.springframework.boot.loader.launch.PropertiesLauncher',
                    str(session), base, provider_origin], env=dict(env, MOJIE_TEST_JDBC_URL=jdbc), check=True)
    cookie, = json.loads(session.read_text())['cookies']
    session_headers['Cookie'] = cookie['name'] + '=' + cookie['value']
    capture('currentUser', 'GET', '/auth/me')
    capture('providers', 'GET', '/providers')
    capture('health', 'GET', '/health')
    capture('capabilities', 'GET', '/system/capabilities')
    project = capture('createProject', 'POST', '/projects', {'title': '契约作品'})['id']
    chapter = capture('createChapter', 'POST', '/projects/' + project + '/chapters', {'title': '目标章'})['id']
    capture('saveChapter', 'PUT', '/chapters/' + chapter + '/content', {'content': '甲\r\n乙😀\r尾', 'expectedVersion': 1})
    capture('sameContent', 'PUT', '/chapters/' + chapter + '/content', {'content': '甲\n乙😀\n尾', 'expectedVersion': 2})
    capture('chapter', 'GET', '/chapters/' + chapter)
    capture('renameChapter', 'PATCH', '/chapters/' + chapter, {'title': '章节新名'})
    capture('revisions', 'GET', '/chapters/' + chapter + '/revisions')
    capture('revision', 'GET', '/chapters/' + chapter + '/revisions/2')
    capture('chapters', 'GET', '/projects/' + project + '/chapters?limit=1')
    capture('projects', 'GET', '/projects?keyword=契约&limit=1')
    capture('project', 'GET', '/projects/' + project)
    setting = capture('createSetting', 'POST', '/projects/' + project + '/settings', {'type': 'CHARACTER', 'title': '甲', 'content': '甲不会游泳。'})['id']
    capture('settings', 'GET', '/projects/' + project + '/settings?type=CHARACTER')
    capture('updateSetting', 'PATCH', '/settings/' + setting, {'type': 'WORLD', 'title': '河流', 'content': '河流湍急。', 'expectedVersion': 1})
    capture('versionConflict', 'PUT', '/chapters/' + chapter + '/content', {'content': '过期版本', 'expectedVersion': 1})
    capture('invalidCursor', 'GET', '/projects?cursor=invalid')
    capture('missingChapter', 'GET', '/chapters/' + str(uuid.uuid4()))
    capture('missingProposal', 'GET', '/edit-proposals/' + str(uuid.uuid4()))
    conversation = capture('createConversation', 'POST', '/projects/' + project + '/conversations', {})['id']
    messages = '/conversations/' + conversation + '/messages'
    message_body = {'expectedConversationSeq': 0, 'content': '只读核查 ' + chapter, 'clientRequestId': str(uuid.uuid4())}
    job = capture('submit', 'POST', messages, message_body)['replyJobId']
    for _ in range(200):
        result = request('GET', '/conversation-reply-jobs/' + job)
        if result['body']['data']['status'] in ['SUCCEEDED', 'FAILED', 'CANCELLED']:
            break
        time.sleep(0.05)
    if result['body']['data']['status'] != 'SUCCEEDED':
        raise RuntimeError(name + ' fixture job failed: ' + str(result))
    capture('replyJobDetail', 'GET', '/conversation-reply-jobs/' + job)
    capture('replyJobList', 'GET', '/conversation-reply-jobs?projectId=' + project)
    capture('trace', 'GET', '/conversation-reply-jobs/' + job + '/trace', headers={'X-Mojie-Diagnostic-Token': env['MOJIE_DEV_TRACE_TOKEN']})
    capture('idempotentRetry', 'POST', messages, message_body)
    capture('idempotencyConflict', 'POST', messages, {**message_body, 'content': '另一请求'})
    capture('terminalCancel', 'POST', '/conversation-reply-jobs/' + job + '/cancel')
    capture('invalidEventCursor', 'GET', '/conversation-reply-jobs/' + job + '/events?afterSeq=-1')
    for (label, path, headers) in [('eventReplay', '/conversation-reply-jobs/' + job + '/events?afterSeq=0', {}), ('lastEventIdPrecedence', '/conversation-reply-jobs/' + job + '/events?afterSeq=0', {'Last-Event-ID': '6'})]:
        with urllib.request.urlopen(urllib.request.Request(base + path, headers={**session_headers, **headers}), timeout=15) as response:
            stream = response.read().decode()
            events = [json.loads(line[5:]) for line in stream.splitlines() if line.startswith('data:')]
            observed[label] = {'status': response.status, 'body': events}
    capture('deleteSetting', 'DELETE', '/settings/' + setting)
    fixtures[name] = observed
try:
    scenario('baseline', 18083, str(args.baseline_jar))
    scenario('candidate', 18084, str(args.candidate_jar))

    def normalize(value, identities, field=None):
        # Durations and job-derived public IDs vary between isolated runs.
        if field == 'processDurationMs' and type(value) is int and value >= 0:
            return '<duration-ms>'
        if field == 'id' and isinstance(value, str) and re.fullmatch('[0-9a-f]{32}', value):
            return identities.setdefault(value, '<public-id-' + str(len(identities) + 1) + '>')
        if isinstance(value, dict):
            return {k: normalize(v, identities, k) for k, v in value.items()}
        if isinstance(value, list):
            return [normalize(v, identities) for v in value]
        if isinstance(value, str):
            if re.fullmatch('\\d{4}-\\d\\d-\\d\\dT[\\d:.]+(?:Z|[+-]\\d\\d:\\d\\d)', value):
                return '<timestamp>'

            def ident(m):
                return identities.setdefault(m[0], '<id-' + str(len(identities) + 1) + '>')
            return re.sub('[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}', ident, value)
        return value
    normalized = {name: normalize(value, {}) for (name, value) in fixtures.items()}
    for (case, value) in normalized['baseline'].items():
        if value != normalized['candidate'][case]:
            errors.append(case)
    args.output.write_text(json.dumps({'cases': len(fixtures['baseline']), 'differences': errors, 'normalizedSamples': normalized}, ensure_ascii=False, indent=2) + '\n')
    print(json.dumps({'cases': len(fixtures['baseline']), 'differences': errors}))
finally:
    for proc in procs:
        proc.terminate()
    for proc in procs:
        try:
            proc.wait(timeout=15)
        except subprocess.TimeoutExpired:
            proc.kill()
            proc.wait()
    storage.cleanup()
    provider.shutdown()
    for schema in schemas:
        sql('DROP SCHEMA ' + schema + ' CASCADE')
if errors:
    raise SystemExit(1)
