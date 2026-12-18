# Dy-Ontop

Dy-Ontop is an open-source dynamic ontology workbench built on Ontop. It connects business concepts such as orders and approvals to live data, so teams can query them with SPARQL and execute controlled actions on the same objects.

Our goal is to make an ontology something a team can build, test, and run from its own repository. Ontology definitions, read mappings, write rules, and automations are editable files. Teams keep control of their data and choose where to run the system.

Dy-Ontop 以 Ontop 为底座，把业务本体、数据查询、动作和自动化连接在一起。配置可以版本管理，并在本地用真实引擎验证。 [中文设计与使用文档](https://github.com/VKG-Is-All-You-Need/dy-ontop/tree/dy-ontop/studio/docs/dy-ontop)

## Download Studio

Choose a desktop download under **Assets** on GitHub Releases. The desktop edition includes Java, DuckDB, the PostgreSQL server used by the examples, and the JDBC drivers for DuckDB and PostgreSQL. The launcher starts the local workbench in your default browser. [Download Dy-Ontop Studio](https://github.com/VKG-Is-All-You-Need/dy-ontop/releases)

| System | Open Studio |
| --- | --- |
| Windows x64 | Open the `windows-x64.msi` installer, then launch Dy-Ontop Studio from Start. The portable ZIP includes `Dy-Ontop Studio.exe`. |
| macOS | Extract the ZIP for Apple silicon or Intel and open `Dy-Ontop Studio.app`. |
| Linux x64 | Extract the archive and open `Dy-Ontop Studio/bin/Dy-Ontop Studio`. |

The example gallery covers inventory queries, reviewed order approval and automatic approval of a new order. Try the examples with their included data, then use **Database drivers** to prepare a connection to your own database. [Studio guide](docs/dy-ontop/11-studio.md)

![Dy-Ontop Studio showing a real order query, its execution trace, and results](https://raw.githubusercontent.com/VKG-Is-All-You-Need/dy-ontop/refs/heads/dy-ontop/studio/docs/dy-ontop/assets/studio-workspace.png)

## What you can build

| Capability | What it does |
| --- | --- |
| Virtual knowledge graphs | Use RDF or OWL and Ontop mappings to query relational data in place with SPARQL. |
| Governed Actions | Define versioned actions that bind inputs with SPARQL, check preconditions, and apply explicit PostgreSQL write mappings with transactions, audit records, and idempotent retries. |
| Agents and automations | Configure human-reviewed action plans and rules that react to committed events. |
| Studio and CLI | Edit, validate, and export configurations, test SPARQL against a live engine, and inspect Action preflight and execution receipts. |

Studio runs the write-back examples against a private PostgreSQL instance on your machine. For your own business data, deploy the Action service and configure callers and roles. [PostgreSQL deployment and workflow configuration](docs/dy-ontop/09-configured-workflows.md)

## Build from source

The Studio source is on the `dy-ontop/studio` development branch.

```sh
git clone --branch dy-ontop/studio https://github.com/VKG-Is-All-You-Need/dy-ontop.git
cd dy-ontop
./mvnw -B -ntp -Pdy-ontop -pl build/distribution -am -DskipTests package
```

The ZIP is in `build/distribution/target/`. Use `dyontop --help` for Studio, the SPARQL endpoint, embedded demos, and the Action service. [Architecture and development docs](https://github.com/VKG-Is-All-You-Need/dy-ontop/tree/dy-ontop/studio/docs/dy-ontop)

Dy-Ontop builds on the open-source Ontop virtual knowledge graph engine. [Ontop project](https://ontop-vkg.org/) · [Apache 2.0 license](LICENSE.txt)
