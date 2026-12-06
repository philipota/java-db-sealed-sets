---
title: "Publishing on GitHub Pages"
---

# Publishing the documentation on GitHub Pages

The site is built from the `docs/` directory with **MkDocs Material** and
deployed with the official GitHub Pages actions. No branch containing generated
HTML is needed, and no secret is used.

**Expected URL:** <https://philipota.github.io/java-db-sealed-sets/>

## One-time activation

1. Open the repository on GitHub.
2. Go to **Settings → Pages**.
3. Under **Build and deployment → Source**, select **GitHub Actions**.
4. Push a change under `docs/`, `mkdocs.yml` or `requirements-docs.txt` to `main`,
   or open **Actions → Deploy GitHub Pages → Run workflow**. The first deployment
   creates the `github-pages` environment and publishes the site.
5. Wait for the workflow to finish, then open the expected URL. GitHub can take
   a few minutes to serve the first deployment.

If the **GitHub Actions** source is not available, check that you have admin
rights on the repository and that GitHub Pages is enabled for the repository's
plan.

## How the deployment works

| Step | Action | Purpose |
|---|---|---|
| Checkout | `actions/checkout` | Read the repository at the triggering commit. |
| Configure | `actions/configure-pages` | Resolve the Pages base URL and metadata. |
| Setup Python | `actions/setup-python` | Install Python 3.12. |
| Install | `pip install -r requirements-docs.txt` | Install MkDocs + Material. |
| Build | `mkdocs build --strict` | Build `docs/` into `site/`. |
| Upload | `actions/upload-pages-artifact` | Package `site/` as the Pages artifact. |
| Deploy | `actions/deploy-pages` | Publish the artifact to the `github-pages` environment. |

The workflow runs on every push to `main` that changes `docs/**`, `mkdocs.yml`,
`requirements-docs.txt` or the workflow itself, and can be started manually
with `workflow_dispatch`. Pull requests do not deploy.

## Site configuration

`mkdocs.yml` at the repository root sets:

- `site_name: java-db-sealed-sets` and the site description.
- `site_url: https://philipota.github.io/java-db-sealed-sets/`.
- `docs_dir: docs`.
- Theme `material` with navigation, search and code-copy features.
- Markdown extensions for admonitions, tables, table of contents, code
  highlighting with line numbers, superfences (including Mermaid diagrams),
  tabs, details and emoji.
- Plugins: `search`.

## Reading experience

- **Code blocks**: line numbers are enabled through `pymdownx.highlight`
  (`linenums: true`); Material provides a **Copy** button for every code block
  (`content.code.copy`).
- **Mermaid diagrams**: fenced `mermaid` blocks are rendered by Mermaid 11 (loaded by
  `docs/assets/js/mermaid-zoom.js`). The same helper adds a toolbar above each
  diagram with **Expand** (lightbox with pan/zoom via `svg-pan-zoom`), **Copy
  source**, **SVG** and **PNG** download buttons. Styles live in
  `docs/assets/css/mermaid-tools.css`.

## Local preview

With Python installed:

```bash
pip install -r requirements-docs.txt
mkdocs serve
```

Open <http://127.0.0.1:8000/>. Use `mkdocs build --strict` to validate the
whole site before pushing.

## Troubleshooting

| Symptom | Likely cause | Fix |
|---|---|---|
| Build fails with `mkdocs: command not found` | Dependencies not installed | Run `pip install -r requirements-docs.txt`. |
| `mkdocs build --strict` reports a missing file | A relative link points to a non-existent page | Fix the link or add the target file. |
| Diagrams not rendered | Mermaid fence not using the `mermaid` language | Use a fenced block with `mermaid`. |
| Deploy job waits forever | The `github-pages` environment requires approval | Approve the deployment in **Actions** or adjust the environment protection rules. |
| 404 after a successful workflow | Pages source is not set to **GitHub Actions** | Recheck **Settings → Pages → Source**. |
| Workflow does not start | The push did not touch `docs/**`, `mkdocs.yml`, `requirements-docs.txt` or `pages.yml`, or it was not on `main` | Use **Run workflow** or push a documentation change to `main`. |

## Custom domain

To serve the site from a custom domain, add the domain in **Settings → Pages →
Custom domain**, configure the DNS records GitHub shows, and update
`mkdocs.yml`:

```yaml
site_url: https://docs.example.org/
```

Do not commit a `CNAME` file unless you also add it to the `docs/` directory;
the Pages workflow publishes only the generated site.
