# Dy-Ontop

Dy-Ontop is an open-source dynamic ontology platform built on Ontop. It connects business concepts such as orders and approvals to live data, so teams can query them with SPARQL and execute controlled actions on the same objects.

Our goal is to make an ontology something a team can build, test, and run from its own repository. Ontology definitions, read mappings, write rules, and automations are editable files. Teams keep control of their data and choose where to run the system.

Dy-Ontop 以 Ontop 为底座，把业务本体、数据查询、动作和自动化连接在一起。配置可以版本管理，并在本地用真实引擎验证。 [中文设计与使用文档](https://github.com/VKG-Is-All-You-Need/dy-ontop/tree/dy-ontop/studio/docs/dy-ontop)

## Download Studio

Preview 11 opens in **Ask Agent**. Start a project, import business sources, review configuration versions, and open Action audit receipts in Studio. The native package includes Java, JDBC drivers, and a local PostgreSQL example. It checks for updates at startup and can verify, install, and restart from **Help → Check for Updates**. [Release page](https://github.com/VKG-Is-All-You-Need/dy-ontop/releases/tag/dyontop-studio-v0.1.0-preview.11)

| System | Open Studio |
| --- | --- |
| Windows x64 | Launch Dy-Ontop Studio from Start after running the installer, or open `Dy-Ontop Studio.exe` from the portable package. [Installer](https://github.com/VKG-Is-All-You-Need/dy-ontop/releases/download/dyontop-studio-v0.1.0-preview.11/dyontop-studio-v0.1.0-preview.11-windows-x64.msi) · [Portable ZIP](https://github.com/VKG-Is-All-You-Need/dy-ontop/releases/download/dyontop-studio-v0.1.0-preview.11/dyontop-studio-v0.1.0-preview.11-windows-x64.zip) |
| macOS (Apple silicon) | Extract the ZIP and open `Dy-Ontop Studio.app`. [Apple silicon ZIP](https://github.com/VKG-Is-All-You-Need/dy-ontop/releases/download/dyontop-studio-v0.1.0-preview.11/dyontop-studio-v0.1.0-preview.11-macos-arm64.zip) |
| macOS (Intel) | Extract the ZIP and open `Dy-Ontop Studio.app`. [Intel Mac ZIP](https://github.com/VKG-Is-All-You-Need/dy-ontop/releases/download/dyontop-studio-v0.1.0-preview.11/dyontop-studio-v0.1.0-preview.11-macos-x64.zip) |
| Linux x64 | Extract the archive and open `Dy-Ontop Studio/bin/Dy-Ontop Studio`. [Linux archive](https://github.com/VKG-Is-All-You-Need/dy-ontop/releases/download/dyontop-studio-v0.1.0-preview.11/dyontop-studio-v0.1.0-preview.11-linux-x64.tar.gz) |

[Preview 11 release and checksums](https://github.com/VKG-Is-All-You-Need/dy-ontop/releases/tag/dyontop-studio-v0.1.0-preview.11)

## Why a business ontology

A purchase order belongs in a decision alongside its supplier and destination. The ontology gives those concepts stable names and relationships over the underlying databases. Studio uses those same relationships to explore the business and explain Action eligibility. In the procurement example, putting a supplier on hold blocks approval of its linked purchase orders. The graph shows which orders were affected and why.

## Watch Agent take a task from import to execution

The development build adds linked project notes in **Ask Agent**, business-view screenshots for Codex Bot, and workspace-scoped Studio commands through CLI and MCP. Agents can reuse project context and request the same commands available in the native window. [Agent workspace guide](docs/dy-ontop/14-agent-workspace.md)

Open **Ask Agent** in the development build and describe the work you want to do. The walkthrough creates a project, imports source files, opens the live ontology, and follows a booking from Action review through its audit receipt. See the native version timeline and restore an earlier configuration from inside Studio. The video also shows tips pointing to real controls, project-scoped skills, and actual MCP import, relationship, and preflight calls. It includes Chinese on-screen instructions, optional English captions, and chapter markers.

[![Dy-Ontop Studio Agent walkthrough showing an imported ontology and its live booking relationships](docs/dy-ontop/assets/dy-ontop-studio-agent-zh.jpg)](https://raw.githubusercontent.com/VKG-Is-All-You-Need/dy-ontop/refs/heads/dy-ontop/studio/docs/dy-ontop/assets/dy-ontop-studio-agent-zh.mp4)

[Watch or download the Agent walkthrough](https://raw.githubusercontent.com/VKG-Is-All-You-Need/dy-ontop/refs/heads/dy-ontop/studio/docs/dy-ontop/assets/dy-ontop-studio-agent-zh.mp4)

## Watch the Studio feature tour

Explore the ontology graph, import relationships from a database, and review governed Actions and their receipts. The tour also shows form-based modeling, automation, and native workspace splitting. The Chinese desktop recording includes on-screen explanations, light interface sound effects, chapters, and selectable English captions.

[![Dy-Ontop Studio feature tour showing the live ontology in the desktop app](docs/dy-ontop/assets/dy-ontop-studio-guide-zh.jpg)](https://raw.githubusercontent.com/VKG-Is-All-You-Need/dy-ontop/refs/heads/dy-ontop/studio/docs/dy-ontop/assets/dy-ontop-studio-guide-zh.mp4)

[Download the 1:25 feature tour](https://raw.githubusercontent.com/VKG-Is-All-You-Need/dy-ontop/refs/heads/dy-ontop/studio/docs/dy-ontop/assets/dy-ontop-studio-guide-zh.mp4) · [Download the 30-second procurement example](https://raw.githubusercontent.com/VKG-Is-All-You-Need/dy-ontop/refs/heads/dy-ontop/studio/docs/dy-ontop/assets/dy-ontop-studio-demo.mp4)

In the development build, click the theme in the workspace header to choose light, dark, or system appearance. Open graph views, selections, and drafts stay in place. Use **Sidebar** to make more room for the graph or a split pane. [Desktop appearance](docs/dy-ontop/11-studio.md#外观和工作区侧栏)

The development build's AI assistant connects to Codex, Claude Code, Gemini CLI and custom JSON stdio adapters. Describe a business model to build a read-only virtual knowledge graph, or describe a state transition to prepare a governed Action draft. [AI CLI setup and walkthrough](docs/dy-ontop/13-ai-cli.md)

The regular workspace offers forms and graph controls. **Ask Agent** opens on a fresh start and guides common tasks with the built-in assistant or a configured AI CLI. **Versions and audit** is built into Studio. Compare configuration changes, reopen an earlier version as a new draft, and inspect who executed an Action and which object version changed. The timeline works out of the box, and projects can optionally mirror snapshots to local Git. The **Agent workspace** previews project skills. The bundled CLI and MCP tools can recognize sources, create workspace drafts, explore relationships, and preflight Actions. [Desktop entry points, project history, CLI, and MCP](docs/dy-ontop/14-agent-workspace.md)

## Connect and design with forms

Open **Business design** to name object types, describe properties and relationships, and inspect published Action inputs. **Set up workspace** can import existing mappings or generate read mappings from JDBC tables and their declared foreign keys. Use **Apply and view graph** to try the model on live data. Published Actions supply the executable forms. The **Source and diagnostics** command is under **Tools**. [Studio guide](docs/dy-ontop/11-studio.md)

## What you can build

| Capability | What it does |
| --- | --- |
| Virtual knowledge graphs | Use RDF or OWL and Ontop mappings to query relational data in place with SPARQL. |
| Governed Actions | Define versioned actions that bind inputs with SPARQL, check preconditions, and apply explicit PostgreSQL write mappings with transactions, audit records, and idempotent retries. |
| Agents and automations | Configure human-reviewed action plans and rules that react to committed events. |
| Studio and CLI | Explore and act on linked objects in the desktop app. The business designer, source workbench, and CLI share the workspace format. |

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
