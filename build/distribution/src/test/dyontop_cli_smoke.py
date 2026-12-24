import io
import json
import os
import re
import subprocess
import sys
import time
from contextlib import contextmanager
from pathlib import Path
from tempfile import TemporaryDirectory
from urllib.error import HTTPError
from urllib.parse import urlencode
from urllib.request import Request, urlopen
from zipfile import ZIP_DEFLATED, ZipFile


def invoke(cli, directory, *args):
    return subprocess.run([cli, *args], cwd=directory, text=True, capture_output=True, timeout=45)


@contextmanager
def service(cli, directory, port_pattern, *args, environment=None):
    log = directory / 'server.log'
    with log.open('w') as stream:
        server = subprocess.Popen([cli, *args, '--port', '0'], cwd=directory,
                                  env={**os.environ, 'ONTOP_LOG_LEVEL': 'INFO', **(environment or {})},
                                  stdout=stream, stderr=subprocess.STDOUT)
        try:
            deadline = time.monotonic() + 45
            while time.monotonic() < deadline:
                output = log.read_text()
                listening = re.search(port_pattern, output)
                if listening:
                    yield f'http://127.0.0.1:{listening[1]}'
                    return
                if server.poll() is not None:
                    break
                time.sleep(0.1)
            raise RuntimeError(f'Dynamic Ontop service failed to start\n{log.read_text()}')
        finally:
            if server.poll() is None:
                server.terminate()
                try:
                    server.wait(timeout=10)
                except subprocess.TimeoutExpired:
                    server.kill()
                    server.wait(timeout=5)


def endpoint(cli, directory, *args):
    return service(cli, directory, r'Tomcat started on port(?:\(s\))?:?\s+(\d+)', *args, '--host', '127.0.0.1')


def json_request(url):
    request = Request(url, headers={'Accept': 'application/sparql-results+json, application/json'})
    with urlopen(request, timeout=10) as response:
        return json.load(response)


def studio_run(base, body, route='run'):
    request = Request(f'{base}/api/{route}', data=json.dumps(body).encode(), headers={'Content-Type': 'application/json'})
    with urlopen(request, timeout=20) as response:
        assert response.headers.get_content_type() == 'application/x-ndjson'
        return [json.loads(line) for line in response]


def export_workspace(base, drafted):
    export = Request(f'{base}/api/export', data=json.dumps(drafted).encode(), headers={'Content-Type': 'application/json'})
    with urlopen(export, timeout=10) as response:
        return response.read()


def verify_workspace_archive(base):
    drafted = {'format': 'r2rml', 'documents': {'mapping': '# R2RML 中文\n', 'query': 'ASK { ?s ?p ?o }'}}
    contents = export_workspace(base, drafted)
    upload = Request(f'{base}/api/import', data=contents, headers={'Content-Type': 'application/zip'})
    with urlopen(upload, timeout=10) as response:
        assert json.load(response) == drafted

    with io.BytesIO() as buffer:
        with ZipFile(buffer, 'w', ZIP_DEFLATED) as archive:
            archive.writestr('orders.rq', ' ' * (1024 * 1024 + 1))
        upload = Request(f'{base}/api/import', data=buffer.getvalue(), headers={'Content-Type': 'application/zip'})
    try:
        urlopen(upload, timeout=10).close()
    except HTTPError as error:
        assert error.code == 400 and 'exceeds' in json.load(error)['message']
    else:
        raise AssertionError('Studio accepted a workspace above the expanded text limit')


def verify_studio(cli, directory):
    listening = r'Dynamic Ontop Studio http://127\.0\.0\.1:(\d+)/'
    startup_archive = directory / 'Saved order workspace.zip'
    with service(cli, directory, listening, 'studio') as base:
        sample = json_request(f'{base}/api/workspace')
        result = studio_run(base, {**sample, 'mode': 'query'})
        assert result[0]['status'] == 'running'
        assert result[-1]['ok'] and len(result[-1]['rows']) == 3, result
        assert result[-1]['rows'][0][-1] == {'kind': 'iri', 'value': 'https://example.org/orders/instance/north/42'}

        plan = studio_run(base, {**sample, 'mode': 'plan'})
        assert plan[-1]['kind'] == 'plan' and 'SELECT' in plan[-1]['plan'] and 'orders' in plan[-1]['plan'], plan
        assert any(step.get('id') == 'reuse' and step['status'] == 'passed' for step in plan), plan
        assert all(step.get('id') != 'result' for step in plan), plan

        duplicate = studio_run(base, {'ontology': 'orders', 'action': 'approveOrder', 'token': 'studio-test',
                                      'parametersText': '{"order":42,"order":74}'}, 'action')
        assert not duplicate[-1]['ok'] and 'duplicate' in duplicate[-1]['message'], duplicate

        ask = 'ASK { <https://example.org/orders/instance/north/42> <https://example.org/orders/status> "PENDING" }'
        edited = {**sample, 'documents': {**sample['documents'], 'query': ask}}
        asked = studio_run(base, {**edited, 'mode': 'query'})
        assert asked[-1].get('kind') == 'boolean' and asked[-1]['value'] is True, asked
        assert any(step.get('id') == 'reuse' and step['status'] == 'passed' for step in asked), asked
        startup_archive.write_bytes(export_workspace(base, edited))

        construct = 'CONSTRUCT { ?s ?p ?o } WHERE { ?s ?p ?o } LIMIT 1'
        graph = studio_run(base, {**sample, 'mode': 'query', 'documents': {**sample['documents'], 'query': construct}})[-1]
        assert graph.get('columns') == ['subject', 'predicate', 'object'] and len(graph['rows']) == 1, graph

        validated = studio_run(base, {**sample, 'mode': 'validate'})
        assert validated[-1]['ok'] and any(step.get('id') == 'actions' and step['status'] == 'passed' for step in validated), validated
        broken = {**sample, 'documents': {**sample['documents'], 'workflows': 'schemaVersion: 500'}}
        result = studio_run(base, {**broken, 'mode': 'validate'})
        assert not result[-1]['ok'] and result[-2]['status'] == 'failed' and result[-2]['id'] == 'actions', result
        verify_workspace_archive(base)

        request = Request(f'{base}/api/run', data=b'{}', headers={'Origin': 'https://example.org', 'Content-Type': 'application/json'})
        try:
            urlopen(request, timeout=10).close()
        except HTTPError as error:
            assert error.code == 403, error
        else:
            raise AssertionError('Studio accepted a cross-origin request')

    token = 'studio-smoke-configured-token'
    with service(cli, directory, listening, 'studio', '--workspace', startup_archive,
                 environment={'DYONTOP_STUDIO_ACTION_TOKEN': token}) as base:
        loaded = json_request(f'{base}/api/workspace')
        assert loaded['startupWorkspace'] and loaded['configuredActionToken'], loaded
        assert token not in json.dumps(loaded)
        assert loaded['documents']['query'] == ask
        assert studio_run(base, {**loaded, 'mode': 'query'})[-1]['value'] is True


def verify(archive, directory):
    install = directory / 'Dy Ontop Install'
    subprocess.run(['unzip', '-q', archive, '-d', install], check=True)
    cli = install / 'dyontop'
    example = install / 'examples' / 'orders-duckdb'
    common = ('--ontology', example / 'orders.ttl', '--mapping', example / 'orders.obda',
              '--properties', example / 'orders.properties')

    version = invoke(cli, directory, '--version')
    assert version.returncode == 0 and 'dyontop version' in version.stdout, version.stderr
    help_page = invoke(cli, directory, '--help')
    assert help_page.returncode == 0 and 'dyontop action --help' in help_page.stdout, help_page.stderr
    action_help = invoke(cli, directory, 'action', '--help')
    assert action_help.returncode == 0 and '--workflows-file' in action_help.stdout, action_help.stderr
    bad_arg = invoke(cli, directory, 'demo', '--unknown')
    assert bad_arg.returncode != 0 and 'dyontop help' in bad_arg.stderr, bad_arg

    query = (example / 'orders.rq').read_text()
    ask = 'ASK { <https://example.org/orders/instance/north/42> <https://example.org/orders/status> "PENDING" }'
    result = invoke(cli, directory, 'query', *common, '--query', example / 'orders.rq')
    assert result.returncode == 0 and 'north,42,PENDING,7' in result.stdout, result

    with endpoint(cli, directory, 'demo') as base:
        result = json_request(f'{base}/sparql?{urlencode({"query": query})}')
        assert len(result['results']['bindings']) == 3, result
        result = json_request(f'{base}/sparql?{urlencode({"query": ask})}')
        assert result['boolean'] is True, result
        portal = json_request(f'{base}/ontop/portalConfig')
        assert portal['title'] == 'Dynamic Ontop DuckDB Orders', portal
        assert len(portal['tabGroups'][0]['tabs']) == 2, portal

    database = directory / 'orders example.duckdb'
    with endpoint(cli, directory, 'demo', '--db-file', database.name) as base:
        assert json_request(f'{base}/sparql?{urlencode({"query": ask})}')['boolean'] is True
    assert database.is_file() and database.stat().st_size > 0, database

    with endpoint(cli, directory, 'endpoint', *common, '--db-url', f'jdbc:duckdb:{database}') as base:
        result = json_request(f'{base}/sparql?{urlencode({"query": query})}')
        assert len(result['results']['bindings']) == 3, result

    verify_studio(cli, directory)


if __name__ == '__main__':
    archive = Path(sys.argv[1]).resolve()
    with TemporaryDirectory(prefix='dyontop-', dir=archive.parent) as temp:
        verify(archive, Path(temp))
    print('Packaged Dynamic Ontop CLI, DuckDB SELECT/ASK, portal, file database and live Studio checks passed.')
