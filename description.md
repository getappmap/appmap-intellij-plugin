> ### Enterprise users
>
> If your company installs AppMap for you, some settings are already set by an administrator. Before you install AppMap or change a setting, ask your AppMap administrator, or read your company's own setup documentation, for example in Confluence.

# See, review and fix code behavior before you ship it

**Behavioral context for coding agents. Pictures and videos for you.**

AI can write a change that passes unit tests and looks reasonable in a diff, yet behaves differently when the application runs. AppMap records actual calls, database queries, HTTP requests and exceptions, giving your coding agent evidence to investigate a change and giving you diagrams to understand what happened before you merge it.

![Dependency map of a running application: services, code, and SQL, and how they connect](https://raw.githubusercontent.com/getappmap/appmap-intellij-plugin/main/assets/dependency-map.webp)

## Give your coding agent runtime evidence

Ask your agent to exercise the application, add integration tests for important scenarios, compare recorded behavior and investigate unexpected changes. Review the evidence for API changes, SQL impact, performance problems and unintended side effects; ask your agent to fix a finding and record the scenario again. The plugin lets you explore recordings and navigate the corresponding code in your editor.

![A behavioral review of the working tree against the baseline: one medium finding, fixed during review, one trace changed](https://raw.githubusercontent.com/getappmap/appmap-intellij-plugin/main/assets/behavioral-review-card.png)

*A real behavioral review: a finding was fixed and the changed behavior re-recorded during review.*

## Keep what you learned with the code

Commit curated, sanitized Gold Traces alongside your code in `gold_traces/`. Developers and agents can start with a shared record of approved behavior, compare a proposed change with that baseline, and update it as the team accepts new behavior. See [Gold Traces](https://appmap.io/architecture).

<img src="https://raw.githubusercontent.com/getappmap/appmap-intellij-plugin/main/assets/gold-traces-workflow.png" alt="Coding agents work the branches. The Gold Traces live on main. Every change is compared against the baseline, and the baseline advances after the merge." width="420">

![Record locally, commit the key traces, agents query over MCP, compare at review, and the baseline advances after the merge](https://raw.githubusercontent.com/getappmap/appmap-intellij-plugin/main/assets/gold-traces-lifecycle.png)

## Set up AppMap for your coding agent

The plugin installs and updates the AppMap command-line tools and indexes recordings locally. It is a convenient way to set up AppMap for agentic development as well as to explore behavior in JetBrains IDE.

Install the plugin and open your project. The plugin supplies the AppMap CLI and maintains the local recording index, making it a convenient starting point for agentic AppMap workflows. Install the [AppMap skills](https://github.com/getappmap/skills) for your coding agent and connect it to the local AppMap MCP server. For Claude Code, use the CLI available on your PATH and run `claude mcp add appmap -- appmap query mcp`. For other MCP clients, configure the `appmap` command with arguments `query`, `mcp`.

The [AppMap skills](https://github.com/getappmap/skills) guide your agent through recording, configuring what is recorded, maintaining Gold Traces, behavioral review and drawing sequence diagrams. Ask your agent: **Set up AppMap for this repository, record an integration scenario, and show me how the application behaves.**

To connect a separate MCP client, see the [MCP reference](https://appmap.io/docs/reference/appmap-mcp.html). Prefer to work without an editor? Follow the [CLI quickstart](https://appmap.io/cli-quickstart). See the [AppMap website](https://appmap.io) for examples, diagrams and videos.

## Keep runtime evidence local

Recording, indexing and querying run in your development environment. AppMap has no cloud data plane for recordings. Gold Traces go where your repository goes; your coding agent's own data-handling policy still applies. Usage telemetry is separate. See [security and data handling](https://appmap.io/security).

## Requirements and Use

**2025.1** and newer JetBrains IDEs are required to use this plugin.

AppMap works best\* with the following:

-   **Languages:** Java, Kotlin, Python, Ruby, and Node.js (TypeScript and JavaScript). In alpha: .NET, React, Swift, and Go.
-   **Frameworks:** Spring, Django, Flask, Ruby on Rails, Nest.js, Next.js, and Express.

Looking for support for your language or stack? New languages appear first on [our GitHub](https://github.com/getappmap).

Refer to the [AppMap documentation](https://appmap.io/docs/appmap-docs.html) for the latest information on supported languages, frameworks, and versions.

[*] AppMap trace recording requires a language-specific library.

## Get Started

1. **Install [the AppMap Plugin](https://plugins.jetbrains.com/plugin/16701-appmap)** from within the code editor or from the marketplace.

2. **Sign in** using an email address to obtain a license key and activate AppMap. It's best to use your work email, so that your license can be easily associated with your organization subscription.

3. **Record your app** by running your tests, or use the "Start with AppMap" menu item ([docs](https://appmap.io/docs/get-started-with-appmap/making-appmap-data.html)).

4. **Connect your coding agent** using the agent setup instructions above.

## Licensing and Security

[Open source MIT license](https://github.com/getappmap/appmap-intellij-plugin/blob/main/LICENSE) | [Terms and conditions](https://appmap.io/community/terms-and-conditions.html)

To learn more about the security of AppMap, and how your data is used, see the AppMap [security disclosure](https://appmap.io/security).

There is [no fee](https://appmap.io/pricing) for personal use of AppMap. Pricing for premium features and integrations is listed on [AppMap's Pricing Page](https://appmap.io/pricing).

*Note: Navie is being deprecated in favor of AppMap skills for your preferred coding agent.*
