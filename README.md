# Dynamic Ontop

**Dynamic Ontop** (**Dyn Ontop**) is an open-source dynamic ontology workbench built on Ontop. It connects business concepts such as orders and approvals to live data, so teams can query them with SPARQL and execute controlled actions on the same objects.

Our goal is to make an ontology something a team can build, test, and run from its own repository. Ontology definitions, read mappings, write rules, and automations are editable files. Teams keep control of their data and choose where to run the system.

Dynamic Ontop 以 Ontop 为底座，把业务本体、数据查询、动作和自动化连接在一起。配置可以版本管理，并在本地用真实引擎验证。 [中文设计与使用文档](https://github.com/VKG-Is-All-You-Need/dy-ontop/tree/dy-ontop/studio/docs/dy-ontop)

## Try Studio

Download the Studio preview ZIP from GitHub Releases and extract it. With Java 11 or newer, run the command below from the extracted directory. [Download Dynamic Ontop Studio](https://github.com/VKG-Is-All-You-Need/dy-ontop/releases)

```sh
./dyontop studio
```

Open `http://127.0.0.1:8120/` on your machine. The included DuckDB order project runs a SPARQL query at startup. Edit the query or configuration, run it again, and inspect each execution stage. On Windows, use `dyontop.bat studio`. [Studio guide](https://github.com/VKG-Is-All-You-Need/dy-ontop/blob/dy-ontop/studio/docs/dy-ontop/11-studio.md)

![Dynamic Ontop Studio showing a real order query, its execution trace, and results](https://raw.githubusercontent.com/VKG-Is-All-You-Need/dy-ontop/refs/heads/dy-ontop/studio/docs/dy-ontop/assets/studio-workspace.png)

## What you can build

| Capability | What it does |
| --- | --- |
| Virtual knowledge graphs | Use RDF or OWL and Ontop mappings to query relational data in place with SPARQL. |
| Governed Actions | Define versioned actions that bind inputs with SPARQL, check preconditions, and apply explicit PostgreSQL write mappings with transactions, audit records, and idempotent retries. |
| Agents and automations | Configure human-reviewed action plans and rules that react to committed events. |
| Studio and CLI | Edit, validate, and export configurations, test SPARQL against a live engine, and inspect Action preflight and execution receipts. |

The preview includes a local workbench and sample data. For real writes, deploy the PostgreSQL Action service and configure the callers and their roles. [PostgreSQL deployment and workflow configuration](https://github.com/VKG-Is-All-You-Need/dy-ontop/blob/dy-ontop/studio/docs/dy-ontop/09-configured-workflows.md)

## Build from source

The Studio source is on the `dy-ontop/studio` development branch.

```sh
git clone --branch dy-ontop/studio https://github.com/VKG-Is-All-You-Need/dy-ontop.git
cd dy-ontop
./mvnw -B -ntp -Pdy-ontop -pl build/distribution -am -DskipTests package
```

The ZIP is in `build/distribution/target/`. Use `dyontop --help` for Studio, the SPARQL endpoint, embedded demos, and the Action service. [Architecture and development docs](https://github.com/VKG-Is-All-You-Need/dy-ontop/tree/dy-ontop/studio/docs/dy-ontop)

Dynamic Ontop builds on the open-source Ontop virtual knowledge graph engine. [Ontop project](https://ontop-vkg.org/) · [Apache 2.0 license](LICENSE.txt)
