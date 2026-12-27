#!/usr/bin/env python3
"""Build an evidence record for an existing main sync. Never deploy or change refs."""
import argparse
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import subprocess
import os
import time
from urllib.parse import urlsplit, parse_qs, urlencode, unquote
from email.utils import parsedate_to_datetime

REPO = 'DevFaso/hms'
# GitHub's merge button appends the sync PR number; allow that one suffix only.
SYNC = re.compile(r'Sync develop ([0-9a-f]{7,40}) into main \(sync #(\d+)\)(?: \(#[0-9]+\))?')
PR = re.compile(r'^Merge pull request #(\d+) from ')
MIGRATION = re.compile(r'^hospital-core/src/main/resources/db/migration/V\d+__[^/]+\.sql$')
MIGRATION_ROOT = 'hospital-core/src/main/resources/db/migration/'
# A change the previous code may not survive, or that loses data. Matched on
# comment-free SQL with whitespace collapsed to single spaces. Relaxing changes
# (DROP DEFAULT, DROP NOT NULL) and ON DELETE / ON UPDATE clauses are not flagged;
# data rewrites (UPDATE) are, since the old code may not understand new values.
DESTRUCTIVE = re.compile(
    r'\bDROP\b(?! (?:DEFAULT|NOT NULL)\b)'
    r'|\bRENAME\b|\bTRUNCATE\b'
    r'|(?<!\bON )\bDELETE\b|(?<!\bON )\bUPDATE\b|\bCREATE UNIQUE INDEX\b'
    r'|\bALTER (?:COLUMN )?(?:IF EXISTS )?"?\w+"? (?:SET DATA )?TYPE\b'
    r'|\bSET NOT NULL\b'
    r'|\bADD (?:CONSTRAINT|PRIMARY KEY|UNIQUE|CHECK|FOREIGN KEY|EXCLUDE)\b'
    r'|\bDO \$',
    re.IGNORECASE)
ADD_COLUMN = re.compile(r'\bADD (?:COLUMN )?(?:IF NOT EXISTS )?"?\w+"?\b(.*)', re.IGNORECASE)


def is_destructive(sql):
    text = re.sub(r'\s+', ' ', re.sub(r'--[^\n]*|/\*.*?\*/', ' ', sql, flags=re.DOTALL))
    if DESTRUCTIVE.search(text):
        return True
    # A NOT NULL column without a default breaks the previous code's inserts.
    for statement in text.split(';'):
        # Split before every sub-command so a later « ALTER … SET DEFAULT » does not
        # count as the added column's default.
        for clause in re.split(r',\s*(?=(?:ADD|ALTER|DROP)\b)', statement, flags=re.IGNORECASE):
            added = ADD_COLUMN.search(clause)
            if added and re.search(r'\bNOT NULL\b', added.group(1), re.I) and not re.search(r'\bDEFAULT\b', added.group(1), re.I):
                return True
    return False


EVIDENCE_START = '<!-- sync-evidence:start -->'
EVIDENCE_END = '<!-- sync-evidence:end -->'
PENDING = {'pending', 'queued', 'in_progress', 'waiting', 'requested'}


def run(*args):
    return subprocess.check_output(args, text=True, encoding='utf-8', timeout=90).strip()


def git(*args):
    return run('git', *args)


class EvidenceBudgetExpired(RuntimeError):
    """A bounded evidence collection may retain its last incomplete snapshot."""


def rate_limit_delay(path, result, deadline):
    # gh does not normally print response headers. A bounded HEAD obtains only
    # response headers; neither bodies nor authentication headers are logged.
    headers = result.stderr + '\n' + result.stdout
    if not re.search(r'^retry-after:', headers, re.IGNORECASE | re.MULTILINE):
        remaining = deadline - time.monotonic()
        if remaining <= 60:
            raise EvidenceBudgetExpired('GitHub evidence wait budget exhausted')
        try:
            response = subprocess.run(['gh', 'api', '--method', 'HEAD', '--include', f'repos/{REPO}/{path}'],
                                      text=True, encoding='utf-8', capture_output=True, timeout=min(30, remaining))
            headers = response.stdout
        except subprocess.TimeoutExpired:
            headers = ''
    retry = re.search(r'^retry-after:\s*([^\r\n]+)', headers, re.IGNORECASE | re.MULTILINE)
    date = re.search(r'^date:\s*([^\r\n]+)', headers, re.IGNORECASE | re.MULTILINE)
    reset = re.search(r'^x-ratelimit-reset:\s*(\d+)', headers, re.IGNORECASE | re.MULTILINE)
    delay = 60
    try:
        if retry:
            delay = int(retry[1]) if retry[1].isdigit() else (parsedate_to_datetime(retry[1]) - parsedate_to_datetime(date[1])).total_seconds()
        elif reset and date:
            delay = int(reset[1]) - parsedate_to_datetime(date[1]).timestamp()
    except (ValueError, TypeError, AttributeError):
        delay = 60
    return max(60, delay)


def api(path, *, paginate=True, deadline=None):
    deadline = deadline if deadline is not None else time.monotonic() + 300
    for attempt in range(4):
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            raise EvidenceBudgetExpired('GitHub evidence wait budget exhausted')
        try:
            options = ['--paginate', '--slurp'] if paginate else []
            result = subprocess.run(['gh', 'api', *options, f'repos/{REPO}/{path}'],
                                    text=True, encoding='utf-8', capture_output=True, timeout=min(90, remaining))
        except subprocess.TimeoutExpired:
            if deadline <= time.monotonic():
                raise EvidenceBudgetExpired('GitHub evidence wait budget exhausted') from None
            if attempt == 3:
                raise RuntimeError('GitHub evidence request timed out') from None
            if 2 ** attempt >= deadline - time.monotonic():
                raise EvidenceBudgetExpired('GitHub evidence wait budget exhausted') from None
            time.sleep(2 ** attempt)
            continue
        if result.returncode == 0:
            value = json.loads(result.stdout)
            return value if paginate else [value]
        # Never retry a plain authorization refusal or include response bodies/tokens.
        limited = 'HTTP 429' in result.stderr or ('HTTP 403' in result.stderr and
                  any(term in result.stderr.lower() for term in ['rate limit', 'secondary limit', 'abuse']))
        if not limited or attempt == 3:
            raise RuntimeError('GitHub evidence request failed; check permissions or rate limits')
        delay = rate_limit_delay(path, result, deadline)
        if delay >= deadline - time.monotonic():
            raise EvidenceBudgetExpired('GitHub evidence wait budget exhausted')
        time.sleep(delay)


def commit(ref):
    # An option or revision expression cannot escape the one commit argument.
    if not re.fullmatch(r'[0-9a-f]{7,40}', ref):
        raise ValueError('Use a main sync commit hash, not a branch or revision expression')
    return git('rev-parse', '--verify', ref + '^{commit}')


def destructive_migrations(head, paths):
    # Conservative text scan: a flagged file is a reason to read it before a
    # rollback, not proof that rollback is unsafe (DROP IF EXISTS is flagged too).
    flagged = []
    for path in paths:
        if is_destructive(git('show', f'{head}:{path}')):
            flagged.append(path)
    return flagged


def inspect_sync(ref, number):
    head = commit(ref)
    parents = git('show', '-s', '--format=%P', head).split()
    match = SYNC.fullmatch(git('show', '-s', '--format=%s', head))
    if len(parents) != 2 or not match or int(match[2]) != number:
        raise ValueError('Expected a two-parent main sync with the requested sync number')
    develop = commit(match[1])
    if develop != parents[1]:
        raise ValueError('The recorded develop commit does not match the sync second parent')
    git('merge-base', '--is-ancestor', head, 'origin/main')
    rollback = parents[0]
    pull_requests = set()
    for line in git('log', '--format=%s', f'{rollback}..{develop}').splitlines():
        found = PR.match(line)
        if found:
            pull_requests.add(int(found[1]))
    changes = [row.split('\t') for row in git('diff', '--name-status', '--find-renames',
               '--diff-filter=ACDMR', rollback, head, '--', MIGRATION_ROOT).splitlines()]
    migrations = [row[1] for row in changes if row[0] == 'A' and MIGRATION.fullmatch(row[1])]
    date = datetime.fromisoformat(git('show', '-s', '--format=%cI', head)).astimezone(timezone.utc).date().isoformat()
    dates = [git('show', '-s', '--format=%cI', rollback)] + git('log', '--format=%cI', f'{rollback}..{develop}').splitlines()
    # A stacked feature can introduce a merge older than previous main. Its
    # committer date, not just rollback date, bounds the PR inventory safely.
    since = min(datetime.fromisoformat(value) for value in dates).astimezone(timezone.utc).isoformat()
    return dict(number=number, main=head, develop=develop, rollback=rollback, date=date, inventory_since=since, prs=sorted(pull_requests), migrations=sorted(migrations), destructive=destructive_migrations(head, sorted(migrations)), migration_changes=[row for row in changes if not (row[0] == 'A' and MIGRATION.fullmatch(row[1]))], introduced=git('rev-list', f'{rollback}..{develop}').splitlines())


def included_prs(data):
    introduced = set(data['introduced'])
    found = {}
    # One paginated inventory, not one request per branch commit. A rebase tip,
    # squash or ordinary merge must still occur in the introduced Git range.
    deadline = time.monotonic() + 300
    page_number = 1
    cutoff = datetime.fromisoformat(data['inventory_since']) if data.get('inventory_since') else None
    while True:
        page = api(f'pulls?state=closed&sort=updated&direction=desc&per_page=100&page={page_number}', paginate=False, deadline=deadline)[0]
        for record in page:
            if record.get('merged_at') and record.get('merge_commit_sha') in introduced:
                found[record['number']] = record['title']
        if len(page) < 100 or (cutoff and page[-1].get('updated_at') and datetime.fromisoformat(page[-1]['updated_at'].replace('Z', '+00:00')) < cutoff):
            break
        page_number += 1
    for number in sorted(set(data['prs']) - set(found)):
        record = api(f'pulls/{number}', paginate=False, deadline=deadline)[0]
        if isinstance(record, dict) and record.get('merged_at') and record.get('merge_commit_sha') in introduced:
            found[number] = record['title']
    # Conventional merge subjects are an independent completeness check.
    if not set(data['prs']).issubset(found):
        missing = ', '.join('#' + str(number) for number in sorted(set(data['prs']) - set(found)))
        raise ValueError('GitHub PR evidence does not cover every merge commit in the sync; missing: ' + missing)
    return sorted(found.items())


def one_line(value):
    text = ' '.join(str(value).split()).replace('<', '&lt;').replace('>', '&gt;')
    text = text.replace(chr(92), chr(92) * 2)
    return re.sub(r'([\[\]()!*_`|])', lambda match: chr(92) + match[0], text)


def check_evidence(sha, excluded_runs=(), deadline=None):
    def request(path):
        return api(path, deadline=deadline) if deadline is not None else api(path)
    rows = []
    for page in request(f'commits/{sha}/check-runs?per_page=100'):
        for check in page['check_runs']:
            links = [check.get('html_url') or '', check.get('details_url') or '']
            if any(f'/actions/runs/{run_id}/' in link + '/' for run_id in excluded_runs for link in links):
                continue
            rows.append((check['name'], check.get('conclusion') or check['status'], check.get('html_url')))
    seen_contexts = set()
    for page in request(f'commits/{sha}/statuses?per_page=100'):
        for status in page:
            if status['context'] in seen_contexts:
                continue
            seen_contexts.add(status['context'])
            rows.append((status['context'], status['state'], status.get('target_url')))
    return sorted(set(rows), key=lambda row: (row[0], row[1], row[2] or ''))


def evidence_snapshot(data, wait_seconds):
    deadline = time.monotonic() + wait_seconds
    request_deadline = deadline if wait_seconds else time.monotonic() + 90
    shas = list(dict.fromkeys([data['main'], data['develop']]))
    evidence = {sha: [] for sha in shas}
    excluded = {}
    try:
        for sha in shas:
            excluded[sha] = [run['id'] for page in api(f'actions/workflows/sync-record.yml/runs?head_sha={sha}&per_page=100', deadline=request_deadline) for run in page['workflow_runs']]
            current = os.environ.get('GITHUB_RUN_ID', '')
            if current.isdigit():
                excluded[sha].append(int(current))
    except EvidenceBudgetExpired:
        return evidence, False
    while True:
        try:
            for sha in shas:
                evidence[sha] = check_evidence(sha, excluded[sha], deadline=request_deadline)
        except EvidenceBudgetExpired:
            return evidence, False
        pending = any(not rows or any(row[1] in PENDING for row in rows) for rows in evidence.values())
        if not pending or time.monotonic() >= deadline:
            return evidence, not pending
        time.sleep(min(60, max(0, deadline - time.monotonic())))


def stable_content(content):
    # Refresh only an explicitly delimited evidence block. Stable identity,
    # migration and PR sections may never be silently replaced.
    if content.count(EVIDENCE_START) != 1 or content.count(EVIDENCE_END) != 1:
        raise ValueError('Record must contain exactly one evidence block')
    before, rest = content.split(EVIDENCE_START)
    _, after = rest.split(EVIDENCE_END)
    return before + EVIDENCE_START + EVIDENCE_END + after


MIGRATION_LINE = re.compile(r'^migrations: [^\n]*\n\n', re.MULTILINE)


def same_stable(saved, generated):
    # A record written before the « migrations: » line existed may gain it on
    # refresh. A record that already carries the line must carry exactly the
    # generated one: it is what the incident commander trusts before a rollback.
    old, new = stable_content(saved), stable_content(generated)
    if old == new:
        return True
    return not MIGRATION_LINE.search(old) and MIGRATION_LINE.sub('', new, count=1) == old


def select_event(event_name, event, sync_ref='', sync_number='', execution_ref=None):
    if event_name == 'workflow_dispatch' and execution_ref != 'refs/heads/main':
        raise ValueError('Manual record generation requires refs/heads/main')
    if event_name == 'workflow_run':
        workflow = event['workflow_run']
        if workflow['head_branch'] != 'main' or workflow['event'] != 'push':
            return None
        sync_ref = workflow['head_sha']
    elif event_name != 'workflow_dispatch':
        return None
    sha = commit(sync_ref)
    match = SYNC.fullmatch(git('show', '-s', '--format=%s', sha))
    if not match and event_name == 'workflow_run':
        return None
    number = sync_number if event_name == 'workflow_dispatch' else match[2]
    if not re.fullmatch(r'[1-9][0-9]*', str(number)):
        raise ValueError('A positive sync number is required')
    data = inspect_sync(sha, int(number))
    return data['main'], data['number']


def write_selection(selection, output):
    with output.open('a', encoding='utf-8', newline='\n') as stream:
        stream.write('created=' + ('true' if selection else 'false') + '\n')
        if selection:
            stream.write(f'sha={selection[0]}\nnumber={selection[1]}\n')


def public_evidence_link(link, sha):
    """Publish code/check references only; never infrastructure-provider URLs."""
    fallback = f'https://github.com/{REPO}/commit/{sha}/checks'
    if not link:
        return fallback
    try:
        parsed = urlsplit(link)
    except ValueError:
        return None
    if parsed.scheme != 'https' or parsed.username or parsed.password:
        return None
    if parsed.netloc == 'github.com' and re.fullmatch(
            rf'/{REPO}/(?:actions/runs/[0-9]+(?:/(?:job|attempts)/[0-9]+)?|runs/[0-9]+|commit/[0-9a-f]{{40}}/checks)', parsed.path):
        return 'https://github.com' + parsed.path
    if parsed.netloc == 'sonarcloud.io':
        query = parse_qs(parsed.query)
        if query.get('id') != ['DevFaso_hms']:
            return None
        safe = {'id': 'DevFaso_hms'}
        if query.get('branch') in [['main'], ['develop']]:
            safe['branch'] = query['branch'][0]
        if len(query.get('pullRequest', [])) == 1 and query['pullRequest'][0].isdigit():
            safe['pullRequest'] = query['pullRequest'][0]
        return 'https://sonarcloud.io/dashboard?' + urlencode(safe)
    return None


def public_evidence_rows(rows, sha):
    for name, state, link in rows:
        safe_link = public_evidence_link(link, sha)
        # Free-form third-party labels can carry deployment identifiers too.
        if (safe_link is None or 'railway' in name.lower()
                or re.search(r'[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}', unquote(unquote(name)))):
            continue
        public_state = state if state in PENDING | {'success', 'failure', 'error', 'cancelled', 'timed_out', 'neutral', 'skipped', 'action_required', 'stale', 'startup_failure', 'unknown'} else 'unknown'
        yield name, public_state, safe_link


def migration_line(data):
    changed = [row for row in data.get('migration_changes', []) if not row[-1].endswith('/changelog.xml')]
    # Code spans show text verbatim, so paths are not Markdown-escaped; only backticks are removed.
    flagged = list(data.get('destructive', [])) + [' → '.join(row) for row in changed]
    if not flagged:
        return 'migrations: additive only'
    return 'migrations: destructive — read before rolling back: ' + ', '.join(f'`{item.replace(chr(96), "")}`' for item in flagged)


def render(data, prs, evidence):
    url = f'https://github.com/{REPO}'
    lines = [f'# Sync #{data["number"]} — {data["date"]}', '',
             'Generated from the existing Git graph and GitHub check evidence. This record does not deploy, merge, or certify clinical acceptance.', '',
             f'- Main commit: [`{data["main"]}`]({url}/commit/{data["main"]})',
             f'- Develop commit included: [`{data["develop"]}`]({url}/commit/{data["develop"]})',
             f'- Rollback point (previous main): [`{data["rollback"]}`]({url}/commit/{data["rollback"]})', '',
             'The rollback point identifies code only. Database migrations and data changes require the reviewed recovery runbook; this record never reverses them.', '',
             migration_line(data), '',
             '## Included pull requests', '']
    lines.extend(f'- [#{number}]({url}/pull/{number})' for number, title in prs)
    if not prs:
        lines.append('No pull-request merge commits were found in the included range.')
    lines += ['', '## Added migrations', '']
    lines.extend(f'- [`{path}`]({url}/blob/{data["main"]}/{path})' for path in data['migrations'])
    if not data['migrations']:
        lines.append('No versioned SQL migrations were added.')
    lines += ['', '## Changed existing migrations and registration', '']
    changes = data.get('migration_changes', [])
    lines.extend('- ' + one_line(' → '.join(row)) for row in changes)
    if not changes:
        lines.append('No other migration-directory changes were found.')
    lines += ['', EVIDENCE_START]
    for name, sha in [('Main', data['main']), ('Develop', data['develop'])]:
        lines += ['', f'## {name} CI and Sonar evidence', '', f'Commit: `{sha}`', '', '| Check | Observed state | Evidence |', '|---|---|---|']
        public_rows = list(public_evidence_rows(evidence[sha], sha))
        for check, state, safe_link in public_rows:
            lines.append(f'| {one_line(check)} | {one_line(state)} | [Open]({safe_link}) |')
        if not public_rows:
            lines.append('| No retained check evidence | Unknown | Inspect commit checks manually |')
    lines += ['', 'Check states are a snapshot of GitHub evidence, not an assertion that every check passed. Re-running generation refreshes that evidence.', EVIDENCE_END, '']
    return '\n'.join(lines)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--sync-commit')
    parser.add_argument('--sync-number', type=int)
    parser.add_argument('--from-event', action='store_true')
    parser.add_argument('--wait-seconds', type=int, default=0)
    parser.add_argument('--output-dir', type=Path, default=Path('docs/releases'))
    args = parser.parse_args()
    if not 0 <= args.wait_seconds <= 900:
        parser.error('wait-seconds must be between 0 and 900')
    if args.from_event:
        selected = select_event(os.environ['GITHUB_EVENT_NAME'], json.loads(Path(os.environ['GITHUB_EVENT_PATH']).read_text(encoding='utf-8')),
                                os.environ.get('SYNC_COMMIT', ''), os.environ.get('SYNC_NUMBER', ''), os.environ.get('GITHUB_REF', ''))
        write_selection(selected, Path(os.environ['GITHUB_OUTPUT']))
        return
    if not args.sync_commit:
        parser.error('sync-commit is required')
    if not args.sync_number or args.sync_number < 1:
        parser.error('sync-number must be positive')
    data = inspect_sync(args.sync_commit, args.sync_number)
    prs = included_prs(data)
    evidence, complete = evidence_snapshot(data, args.wait_seconds)
    args.output_dir.mkdir(parents=True, exist_ok=True)
    output = args.output_dir / f'{data["date"]}-sync-{args.sync_number}.md'
    output.write_text(render(data, prs, evidence), encoding='utf-8', newline='\n')
    print(output.as_posix())
    if args.wait_seconds and not complete:
        raise SystemExit('Evidence is still pending after the bounded wait; artifact retained, publication withheld. Retry after checks finish.')


if __name__ == '__main__':
    main()
