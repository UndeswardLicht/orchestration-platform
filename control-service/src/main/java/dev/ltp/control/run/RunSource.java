package dev.ltp.control.run;

/** Who started a run: the web app (session sign-in) or a pipeline with an API token (US-15, Sprint 4). */
public enum RunSource {
    UI,
    API
}
