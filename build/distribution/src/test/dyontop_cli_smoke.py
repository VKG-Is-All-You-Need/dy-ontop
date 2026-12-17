import json
import os
import re
import subprocess
import sys
import time
from contextlib import contextmanager
from pathlib import Path
from tempfile import TemporaryDirectory
from urllib.parse import urlencode
from urllib.request import Request, urlopen


def invoke(cli, directory, *args):
    return subprocess.run([cli, *args], cwd=directory, text=True, capture_output=True, timeout=45)


@contextmanager
def endpoint(cli, directory, *args):
    log = directory / 'server.log'
    with log.open('w') as stream:
        server = subprocess.Popen([cli, *args, '--host', '127.0.0.1', '--port', '0'], cwd=directory,
                                  env={**os.environ, 'ONTOP_LOG_LEVEL': 'INFO'}, stdout=stream, stderr=subprocess.STDOUT)
        try:
            deadline = time.monotonic() + 45
            while time.monotonic() < deadline:
                output = log.read_text()
                listening = re.search(r'Tomcat started on port(?:\(s\))?:?\s+(\d+)', output)
                if listening:
                    yield f'http://127.0.0.1:{listening[1]}'
                    return
                if server.poll() is not None:
                    break
                time.sleep(0.1)
            raise RuntimeError(f'Dy-Ontop endpoint failed to start\n{log.read_text()}')
        finally:
            if server.poll() is None:
                server.terminate()
                try:
                    server.wait(timeout=10)
                except subprocess.TimeoutExpired:
                    server.kill()
                    server.wait(timeout=5)


def json_request(url):
    request = Request(url, headers={'Accept': 'application/sparql-results+json, application/json'})
    with urlopen(request, timeout=10) as response:
        return json.load(response)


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
        assert portal['title'] == 'Dy-Ontop DuckDB Orders', portal
        assert len(portal['tabGroups'][0]['tabs']) == 2, portal

    database = directory / 'orders example.duckdb'
    with endpoint(cli, directory, 'demo', '--db-file', database.name) as base:
        assert json_request(f'{base}/sparql?{urlencode({"query": ask})}')['boolean'] is True
    assert database.is_file() and database.stat().st_size > 0, database

    with endpoint(cli, directory, 'endpoint', *common, '--db-url', f'jdbc:duckdb:{database}') as base:
        result = json_request(f'{base}/sparql?{urlencode({"query": query})}')
        assert len(result['results']['bindings']) == 3, result


if __name__ == '__main__':
    archive = Path(sys.argv[1]).resolve()
    with TemporaryDirectory(prefix='dyontop-', dir=archive.parent) as temp:
        verify(archive, Path(temp))
    print('Packaged Dy-Ontop CLI, DuckDB SELECT/ASK, portal and file database passed.')
