# Dy-Ontop

Dy-Ontop is an open-source dynamic ontology platform built on Ontop. It connects business concepts such as orders and approvals to live data, so teams can query them with SPARQL and execute controlled actions on the same objects.

Our goal is to make an ontology something a team can build, test, and run from its own repository. Ontology definitions, read mappings, write rules, and automations are editable files. Teams keep control of their data and choose where to run the system.

Dy-Ontop 以 Ontop 为底座，把业务本体、数据查询、动作和自动化连接在一起。配置可以版本管理，并在本地用真实引擎验证。 [中文设计与使用文档](https://github.com/VKG-Is-All-You-Need/dy-ontop/tree/dy-ontop/studio/docs/dy-ontop)

## Watch the Studio demo

See an order go from the approval inbox to a confirmed action with an execution receipt. The full 25-second demo also shows automated approval and inventory.

[![Dy-Ontop Studio desktop demo showing order selection, confirmation, and the approval receipt](docs/dy-ontop/assets/dy-ontop-studio-demo.gif)](https://github.com/VKG-Is-All-You-Need/dy-ontop/releases/download/dyontop-studio-v0.1.0-preview.5/dy-ontop-studio-demo.mp4)

[Watch the full demo (MP4)](https://github.com/VKG-Is-All-You-Need/dy-ontop/releases/download/dyontop-studio-v0.1.0-preview.5/dy-ontop-studio-demo.mp4)

## Download Studio

Preview 5 opens in a native desktop window. Choose the package for your system under **Assets** on GitHub Releases. The package includes Java, the example PostgreSQL server, and the DuckDB and PostgreSQL JDBC drivers. [Download Dy-Ontop Studio](https://github.com/VKG-Is-All-You-Need/dy-ontop/releases)

| System | Open Studio |
| --- | --- |
| Windows x64 | Open the `windows-x64.msi` installer, then launch Dy-Ontop Studio from Start. The portable ZIP includes `Dy-Ontop Studio.exe`. |
| macOS | Extract the ZIP for Apple silicon or Intel and open `Dy-Ontop Studio.app`. |
| Linux x64 | Extract the archive and open `Dy-Ontop Studio/bin/Dy-Ontop Studio`. |

Studio opens to an order approval inbox with local sample data. Select an order, review the approval checks and inputs, then confirm the action and see its receipt. Open the advanced workbench when you need SPARQL, generated SQL, or configuration files. Studio also includes inventory and automation examples. [Studio guide](docs/dy-ontop/11-studio.md)

## What you can build

| Capability | What it does |
| --- | --- |
| Virtual knowledge graphs | Use RDF or OWL and Ontop mappings to query relational data in place with SPARQL. |
| Governed Actions | Define versioned actions that bind inputs with SPARQL, check preconditions, and apply explicit PostgreSQL write mappings with transactions, audit records, and idempotent retries. |
| Agents and automations | Configure human-reviewed action plans and rules that react to committed events. |
| Studio and CLI | Review and approve business objects in the desktop app, or use the advanced workbench and CLI to author and test configurations. |

Studio runs the write-back examples against a private PostgreSQL instance on your machine. For your own business data, deploy the Action service and configure callers and roles. [PostgreSQL deployment and workflow configuration](docs/dy-ontop/09-configured-workflows.md)

## Build from source

The Studio source is on the `dy-ontop/studio` development branch.

```sh
git clone --branch dy-ontop/studio https://github.com/VKG-Is-All-You-Need/dy-ontop.git
cd dy-ontop
./mvnw -B -ntp -Pdy-ontop -pl build/distribution -am -DskipTests package
```

The ZIP is in `build/distribution/target/`. Use `dyontop --help` for the optional browser-based developer workbench, the SPARQL endpoint, embedded demos, and the Action service. [Architecture and development docs](https://github.com/VKG-Is-All-You-Need/dy-ontop/tree/dy-ontop/studio/docs/dy-ontop)

Dy-Ontop builds on the open-source Ontop virtual knowledge graph engine. [Ontop project](https://ontop-vkg.org/) · [Apache 2.0 license](LICENSE.txt)
