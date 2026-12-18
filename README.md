# Dy-Ontop

Dy-Ontop is an open-source dynamic ontology platform built on Ontop. It connects business concepts such as orders and approvals to live data, so teams can query them with SPARQL and execute controlled actions on the same objects.

Our goal is to make an ontology something a team can build, test, and run from its own repository. Ontology definitions, read mappings, write rules, and automations are editable files. Teams keep control of their data and choose where to run the system.

Dy-Ontop 以 Ontop 为底座，把业务本体、数据查询、动作和自动化连接在一起。配置可以版本管理，并在本地用真实引擎验证。 [中文设计与使用文档](https://github.com/VKG-Is-All-You-Need/dy-ontop/tree/dy-ontop/studio/docs/dy-ontop)

## Download Studio

Preview 8 brings Orca-style tab groups and drag-to-split to Dy-Ontop Studio. Open several workspaces, each with its own JDBC connection, ontology, and published Action. Drag tabs between groups or to the edges to split, and reopen Studio to restore the arrangement. The package includes Java, the example PostgreSQL server, and DuckDB and PostgreSQL JDBC drivers. [Download Dy-Ontop Studio](https://github.com/VKG-Is-All-You-Need/dy-ontop/releases)

| System | Open Studio |
| --- | --- |
| Windows x64 | Launch Dy-Ontop Studio from Start after running the installer, or open `Dy-Ontop Studio.exe` from the portable package. [Installer](https://github.com/VKG-Is-All-You-Need/dy-ontop/releases/download/dyontop-studio-v0.1.0-preview.8/dyontop-studio-v0.1.0-preview.8-windows-x64.msi) · [Portable ZIP](https://github.com/VKG-Is-All-You-Need/dy-ontop/releases/download/dyontop-studio-v0.1.0-preview.8/dyontop-studio-v0.1.0-preview.8-windows-x64.zip) |
| macOS | Extract the ZIP and open `Dy-Ontop Studio.app`. [Apple silicon](https://github.com/VKG-Is-All-You-Need/dy-ontop/releases/download/dyontop-studio-v0.1.0-preview.8/dyontop-studio-v0.1.0-preview.8-macos-arm64.zip) · [Intel](https://github.com/VKG-Is-All-You-Need/dy-ontop/releases/download/dyontop-studio-v0.1.0-preview.8/dyontop-studio-v0.1.0-preview.8-macos-x64.zip) |
| Linux x64 | Extract the archive and open `Dy-Ontop Studio/bin/Dy-Ontop Studio`. [Linux archive](https://github.com/VKG-Is-All-You-Need/dy-ontop/releases/download/dyontop-studio-v0.1.0-preview.8/dyontop-studio-v0.1.0-preview.8-linux-x64.tar.gz) |

## Build a worklist with your data

Open **Set up workspace**, connect your JDBC read source and load your published Actions. Import an existing ontology and read mapping, reuse a Studio ZIP, or generate a read mapping from a table with a primary key. Studio can carry the selected Action's object class and row IRI into the generated mapping. Choose the object type and Action to open the worklist. Operators can check readiness, view details, review a typed form, and see the execution receipt without writing SPARQL. [Studio guide](docs/dy-ontop/11-studio.md)

## Watch two live workspaces

This recording shows the packaged desktop app with two independent PostgreSQL databases. It opens and moves tabs, splits the workspace horizontally and vertically, and submits Actions against each database.

[![Dy-Ontop Studio showing a native split between two PostgreSQL workspaces](docs/dy-ontop/assets/dy-ontop-studio-demo.gif)](https://github.com/VKG-Is-All-You-Need/dy-ontop/releases/download/dyontop-studio-v0.1.0-preview.8/dy-ontop-studio-demo.mp4)

[Watch the full demo (MP4)](https://github.com/VKG-Is-All-You-Need/dy-ontop/releases/download/dyontop-studio-v0.1.0-preview.8/dy-ontop-studio-demo.mp4)

## What you can build

| Capability | What it does |
| --- | --- |
| Virtual knowledge graphs | Use RDF or OWL and Ontop mappings to query relational data in place with SPARQL. |
| Governed Actions | Define versioned actions that bind inputs with SPARQL, check preconditions, and apply explicit PostgreSQL write mappings with transactions, audit records, and idempotent retries. |
| Agents and automations | Configure human-reviewed action plans and rules that react to committed events. |
| Studio and CLI | Review and approve business objects in the desktop app, or use the advanced workbench and CLI to author and test configurations. |

Studio runs the write-back examples against a private PostgreSQL instance on your machine. For your own business data, publish the explicitly configured PostgreSQL write Action and set up callers and roles. JDBC table import covers the read side. [PostgreSQL deployment and workflow configuration](docs/dy-ontop/09-configured-workflows.md)

## Build from source

The Studio source is on the `dy-ontop/studio` development branch.

```sh
git clone --branch dy-ontop/studio https://github.com/VKG-Is-All-You-Need/dy-ontop.git
cd dy-ontop
./mvnw -B -ntp -Pdy-ontop -pl build/distribution -am -DskipTests package
```

The ZIP is in `build/distribution/target/`. Use `dyontop --help` for the optional browser-based developer workbench, the SPARQL endpoint, embedded demos, and the Action service. [Architecture and development docs](https://github.com/VKG-Is-All-You-Need/dy-ontop/tree/dy-ontop/studio/docs/dy-ontop)

Dy-Ontop builds on the open-source Ontop virtual knowledge graph engine. [Ontop project](https://ontop-vkg.org/) · [Apache 2.0 license](LICENSE.txt)
