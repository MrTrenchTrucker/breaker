"""Refusals end-to-end proof for the Breaker stack.

Independent checks against a stack that is up, through the one published port only;
this script never starts or stops containers. Each check prints one verdict line (PASS,
FAIL or SKIP); one RESULT line closes the run. Exit 0 on RESULT PASS, or on RESULT PASS
WITH SKIP when --allow-skip N names every skipped check; 2 on RESULT INCOMPLETE; 1 on FAIL,
which always wins. Usage: prove_refusals_e2e.py --base-url URL [--allow-skip N] ...
Check 4 (the login cap) runs LAST. Tokens come from
PROVE_USER_TOKEN and PROVE_AGENT_TOKEN, minted by the stack and never fixed; a check that
needs a missing token FAILs and names the variable. Check 7 uploads one real audio file,
polls the job to done or failed, and reads the logs only after that. No secret or
transcript text is printed.
"""
import argparse
import json
import os
import secrets
import socket
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import prove_refusals_inputs as inputs  # noqa: E402
import prove_refusals_job as job  # noqa: E402
import prove_refusals_lib as lib  # noqa: E402

REPO_ROOT = os.path.normpath(os.path.join(HERE, '..', '..', '..'))
SYNC_API_ROUTE = '/v1/auth/devices'         # openapi.yaml:1354, user-only
WHISPER_ROUTE = '/v1/audio/transcriptions'  # openapi.yaml:12
ADMIN_ROUTE = '/v1/admin/reset-account'     # openapi.yaml:2360
INTERNAL_PROBE = '/internal/v1/token/use'   # nginx.conf.template:95-97
MAX_RETRY_AFTER_SECONDS = 3600              # RateLimitEnforcement.kt:38
SELFTEST_LOGIN_WAIT_S = 3.0                 # the in-process fake's window is shortened to match


def run_checks(base_url, env_file, logs_file, logs_cmd,
               user_token=None, agent_token=None, audio_file=None, login_wait=None):
    """Run the checks in the fixed order (check 4 last)."""
    check_1(base_url)
    check_2(base_url, user_token)
    check_3(base_url, agent_token)
    check_5(base_url)
    check_6(base_url, env_file)
    check_7(base_url, user_token, logs_file, logs_cmd, audio_file)
    check_4(base_url, login_wait)


def selftest():
    """Offline proof: drive the real check code against an in-process fake."""
    tests_dir = os.path.join(REPO_ROOT, '..', 'tests', 'unit', 'server', 'deploy')
    sys.path.insert(0, tests_dir)
    import shutil, tempfile
    from refusals_fake_core import INTERNAL_PORT_KEYS
    from refusals_fake_server import FakeStack
    workdir = tempfile.mkdtemp(prefix='refusals-selftest-')
    logs_file, env_file, audio_file = inputs.selftest_files(workdir, INTERNAL_PORT_KEYS)
    env = dict(os.environ, LOGS_FILE=logs_file, ENV_FILE=env_file)
    stack = FakeStack(env=env, login_window_s=SELFTEST_LOGIN_WAIT_S).start()
    try:
        print('selftest: in-process fake, zero external connections')
        run_checks(stack.base_url, env_file, logs_file, None,
                   user_token=stack.mint_user_token(),
                   agent_token=stack.mint_agent_token('transcribe'),
                   audio_file=audio_file, login_wait=SELFTEST_LOGIN_WAIT_S)
        return lib.finish()
    finally:
        stack.stop()
        shutil.rmtree(workdir, ignore_errors=True)


def check_1(base_url):
    """No token -> 401 on the sync-api route and on the whisper route."""
    first = lib.http_request('GET', base_url + SYNC_API_ROUTE)
    second = lib.http_request('POST', base_url + WHISPER_ROUTE, '{}')
    name = 'check 1 no token refused on the session and whisper routes'
    if first.status == 401 and second.status == 401:
        lib.pass_(name)
    else:
        lib.fail('%s: sync-api status %s, whisper status %s'
                 % (name, first.status, second.status))


def check_2(base_url, user_token):
    """A valid USER session token on the admin route -> 403, the role refusal, once the same
    token answers 200 on the session route (the control). A 404 means an admin token was
    passed as the user token, so it FAILs. The username is an unknown random name.
    """
    name = 'check 2 user token refused on the admin route'
    if user_token is None:
        lib.fail('%s: PROVE_USER_TOKEN is not set' % name)
        return
    control = lib.http_request('GET', base_url + SYNC_API_ROUTE, headers=lib.bearer_headers(user_token))
    if control.status != 200:
        lib.fail('%s: control, PROVE_USER_TOKEN gets status %s, expected 200' % (name, control.status))
        return
    username = 'proof-unknown-' + secrets.token_hex(8)
    resp = lib.http_request('POST', base_url + ADMIN_ROUTE, {'username': username},
                            lib.bearer_headers(user_token))
    if resp.status == 403:
        lib.pass_(name)
    elif resp.status == 404:
        lib.fail('%s: status 404; PROVE_USER_TOKEN may be an admin token' % name)
    else:
        lib.fail('%s: status %s, expected 403' % (name, resp.status))


def check_3(base_url, agent_token):
    """An AGENT token on a user-only route -> 403."""
    name = 'check 3 agent token refused on the user-only route'
    if agent_token is None:
        lib.fail('%s: PROVE_AGENT_TOKEN is not set' % name)
        return
    resp = lib.http_request('GET', base_url + SYNC_API_ROUTE, headers=lib.bearer_headers(agent_token))
    if resp.status == 403:
        lib.pass_(name)
    else:
        lib.fail('%s: status %s, expected 403' % (name, resp.status))


def check_5(base_url):
    """The proxy never forwards /internal/: only a 404 whose body is not a JSON object passes."""
    resp = lib.http_request('GET', base_url + INTERNAL_PROBE)
    name = 'check 5 the proxy never forwards /internal/'
    if resp.status == 404 and not lib.is_json_object(resp.body):
        lib.pass_(name)
    elif resp.status == 404:
        lib.fail('%s: a 404 with a JSON object body, answered by another layer' % name)
    else:
        lib.fail('%s: status %s, expected the proxy 404' % (name, resp.status))


def check_6(base_url, env_file):
    """Each internal service port does not answer from the host. Before "refused" is
    trusted the host must reach the published port of --base-url; when it cannot, the
    check FAILs, because silent internal ports prove nothing without that control.
    """
    name = 'check 6 internal ports silent'
    host, _port = lib.published_endpoint(base_url)
    if host is None:
        lib.fail('%s: port probe cannot see an open port' % name)
        return
    try:
        ports = lib.internal_ports(env_file)
    except OSError:
        lib.fail('%s: the env file is not readable' % name)
        return
    if not ports:
        lib.skip(name, 'no env file with internal ports is set')
        return
    answering = []
    for internal in ports:
        try:
            socket.create_connection((host, internal),
                                     timeout=lib.PORT_TIMEOUT_SECONDS).close()
            answering.append(internal)
        except OSError:
            pass
    if answering:
        lib.fail('%s: port(s) answered on the host: %s'
                 % (name, ', '.join(str(p) for p in answering)))
    else:
        lib.pass_(name)
    print('NOTE docker bridge addresses are out of scope; only host addresses were tried')


def check_7(base_url, user_token, logs_file, logs_cmd, audio_file=None):
    """Dictation job: one audio file part is uploaded and the job is polled to done or
    failed. The logs are read only after that, and the check FAILs only if the transcript
    text the owner gets back is in them. SKIP, never PASS, when the job fails, the poll is
    rate limited or cut short, or the transcript is under the minimum length.
    """
    name = 'check 7 dictation transcript leaves no trace in the logs'
    if user_token is None:
        lib.fail('%s: PROVE_USER_TOKEN is not set' % name)
        return
    if audio_file is None:
        lib.skip(name, 'no --audio file given')
        return
    try:
        audio = job.read_audio(audio_file)
    except OSError:
        lib.fail('%s: the audio file is not readable' % name)
        return
    body, content_type = lib.build_multipart(job.BOUNDARY, job.AUDIO_FILENAME, audio)
    headers = lib.bearer_headers(user_token)
    headers['Content-Type'] = content_type
    resp = lib.http_request('POST', base_url + WHISPER_ROUTE, body, headers)
    if resp.status == 401:
        lib.fail('%s: PROVE_USER_TOKEN was refused on the upload (status 401)' % name)
        return
    if resp.status in (404, 503):
        lib.skip(name, 'no transcription service is set on this stack')
        return
    if resp.status != 202:
        lib.fail('%s: the job was not accepted, status %s' % (name, resp.status))
        return
    try:
        job_id = json.loads(resp.body).get('job_id')
    except ValueError:
        job_id = None
    if job_id is None:
        lib.fail('%s: the job answer carried no job_id' % name)
        return
    cap = job.poll_limit(REPO_ROOT)
    if cap is None:
        lib.fail('%s: the poll limit constant is not readable from the source' % name)
        return
    state, value = job.poll_to_terminal(base_url, user_token, job_id, cap)
    if state == 'error':
        lib.fail('%s: the job poll answered status %s' % (name, value))
    elif state == 'rate_limited':
        lib.skip(name, 'the job poll was rate limited (429); no transcript was read')
    elif state == 'exhausted':
        lib.skip(name, 'the job did not finish within %d polls' % cap)
    elif state == 'failed':
        lib.skip(name, 'the job failed; there is no transcript to check')
    elif not isinstance(value, str):
        lib.skip(name, 'the done body carried no transcript text')
    elif len(value) < job.MIN_TRANSCRIPT_CHARS:
        lib.skip(name, 'the transcript is under %d characters' % job.MIN_TRANSCRIPT_CHARS)
    else:
        logs, reason = job.collect_logs(logs_file, logs_cmd)
        if logs is None:
            lib.skip(name, reason)
        elif not job.poll_line_present(logs, job_id):
            lib.skip(name, job.POLL_LINE_MISSING)
        elif value in logs:
            lib.fail('%s: the transcript text appears in the compose logs' % name)
        else:
            lib.pass_(name)


def check_4(base_url, login_wait=None):
    """Login cap: cap+1 tries, a new unknown username per try so no pair locks;
    cap and window read from the code constants, never guessed. Runs LAST."""
    per_address, _, window_seconds = lib.read_rate_limits(REPO_ROOT)
    window = window_seconds if window_seconds is not None else 'not readable'
    print('NOTE the login limit window is %s seconds' % window)
    name = 'check 4 login cap refused with 429 and Retry-After'
    if per_address is None:
        lib.fail('%s: the login cap constant is not readable from the source' % name)
        return
    wait = login_wait if login_wait is not None else window_seconds
    if wait is None:
        lib.fail('%s: the login window is not readable, so no wait is possible' % name)
        return
    time.sleep(wait)
    print('NOTE waited %s seconds before the first login try; the login window is '
          'WINDOW_MS in RateLimitCounterStore.kt' % wait)
    verifier = lib.hex_to_b64(secrets.token_hex(32))
    statuses, retry_after = [], None
    for _ in range(per_address + 1):
        resp = lib.http_request('POST', base_url + '/v1/auth/login',
                                {'username': 'proof-unknown-' + secrets.token_hex(4),
                                 'auth_verifier': verifier})
        statuses.append(resp.status)
        if resp.status == 429:
            retry_after = lib.retry_after_seconds(resp.headers)
    head_ok = all(status == 401 for status in statuses[:per_address])
    cap_ok = (len(statuses) == per_address + 1 and statuses[per_address] == 429
              and retry_after is not None
              and 1 <= retry_after <= MAX_RETRY_AFTER_SECONDS)
    if head_ok and cap_ok:
        lib.pass_(name)
    else:
        lib.fail('%s: statuses %s, Retry-After %s' % (name, statuses, retry_after))


def main(argv=None):
    parser = argparse.ArgumentParser(description='Refusals end-to-end proof.')
    parser.add_argument('--base-url', default=None, help='base URL of the one published port')
    parser.add_argument('--logs-cmd', default='docker compose logs', help='log source command for check 7')
    parser.add_argument('--logs-file', default=None, help='read this log file instead of running --logs-cmd')
    parser.add_argument('--env-file', default=None, help='stack env file carrying the internal ports')
    parser.add_argument('--audio', default=None,
                        help='a spoken PCM 16-bit mono WAV for check 7 (without it, check 7 is skipped)')
    parser.add_argument('--login-wait-seconds', type=float, default=None,
                        help='seconds check 4 waits before its tries (default: the login window)')
    parser.add_argument('--allow-skip', type=int, action='append', default=[], metavar='N',
                        help='accept check N as skipped: RESULT PASS WITH SKIP (repeatable)')
    parser.add_argument('--selftest', action='store_true',
                        help='offline proof on the fake; expects RESULT PASS, no skip')
    args = parser.parse_args(argv)
    if inputs.usage_error(args):
        return 2
    if args.selftest:
        return selftest()
    if inputs.refuse_tokens(os.environ):
        return lib.finish()
    user_token, agent_token = lib.prepare_tokens()
    run_checks(args.base_url, args.env_file, args.logs_file, args.logs_cmd,
               user_token=user_token, agent_token=agent_token, audio_file=args.audio,
               login_wait=args.login_wait_seconds)
    return lib.finish(args.allow_skip)


if __name__ == '__main__':
    sys.exit(lib.run_guarded(main))
