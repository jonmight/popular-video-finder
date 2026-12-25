# Popular Video Finder

A local, adults-only Streamlit app to collect public video metadata from listing pages you supply. Filter by title or tag, sort by available view counts, and export CSV. **It does not download or play videos, and it does not rank the entire internet.**

## Run

```bash
python -m pip install -r requirements.txt
streamlit run app.py
```

Open the local address printed in your terminal. Enter one or more public popular/most-viewed listing URLs (one per line). If a site's video links aren't discovered, customize the CSS selector. Access only pages where automated retrieval is permitted; the app checks robots.txt, does not bypass logins or anti-bot restrictions, and limits requests. Counts and tags are only available where the source publishes them in metadata. View counts across sites may not be comparable.

This GitHub repository contains source code, not a deployed website. Running Streamlit on a shared/public server requires additional access controls and safeguards against fetching private-network URLs.
