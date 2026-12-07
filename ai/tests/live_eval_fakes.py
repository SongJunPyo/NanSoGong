"""실제 Spring 품질 평가(evals/live.py · coupon · recipe · new_menu) 테스트가 같이 쓰는 가짜 Spring · 가짜 로컬 DB."""


class FakeSpring:
    """시작 요청마다 새 작업을 만든다. outcomes 순서대로 작업 결과를 정한다.

    결과 하나: {"suggestion": {...}} 이면 SUCCEEDED + 그 제안 저장, {"errorCode": "..."} 이면 FAILED, None 이면 시간 초과(작업이 끝나지 않음).
    """

    def __init__(self, *outcomes, menus=(), items=()):
        self._outcomes = list(outcomes)
        self.menus, self.items = list(menus), list(items)
        self.posts: list[tuple[str, dict | None]] = []
        self.jobs: dict[int, dict] = {}
        self.saved: dict[int, dict] = {}

    def store_post(self, path, body=None, **params):
        self.posts.append((path, body))
        job_id = len(self.posts)
        outcome = self._outcomes.pop(0)
        if outcome is None:
            self.jobs[job_id] = {"jobId": job_id, "status": "RUNNING"}
        elif "suggestion" in outcome:
            suggestion_id = 100 + job_id
            self.saved[suggestion_id] = {**outcome["suggestion"], "suggestionId": suggestion_id}
            self.jobs[job_id] = {"jobId": job_id, "status": "SUCCEEDED", "errorCode": None, "suggestionId": suggestion_id}
        else:
            self.jobs[job_id] = {"jobId": job_id, "status": "FAILED", "errorCode": outcome["errorCode"], "suggestionId": None}
        return {"jobId": job_id, "status": "PENDING"}

    def job(self, job_id):
        return self.jobs[job_id]

    def store_get(self, path, **params):
        if path == "/menus":
            return self.menus
        if path == "/inventory-items":
            return {"content": self.items}
        return self.saved[int(path.rsplit("/", 1)[1])]


class FakeDb:
    """작업 번호 → (추적 ID, 고친 횟수). 정하지 않은 작업은 (trace-<번호>, None)."""

    def __init__(self, revisions: dict[int, int] | None = None):
        self._revisions = revisions or {}

    def job_record(self, job_id):
        return f"trace-{job_id}", self._revisions.get(job_id)


def no_wait(read, timeout):
    """기다리지 않고 한 번 읽는다. 끝나지 않은 작업이면 시간 초과(None)로 본다."""
    view = read()
    return view if view["status"] in ("SUCCEEDED", "FAILED") else None
