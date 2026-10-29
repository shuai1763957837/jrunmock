import { describe, expect, it } from "vitest";

import { JobManager } from "../src/job-manager";

function sleep(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

describe("job-manager", () => {
  it("should run and persist success result", async () => {
    const manager = new JobManager();
    const record = manager.start("trace", 1001, async () => ({ success: true, value: 1 }));
    expect(record.status).toBe("running");

    const completed = await manager.wait(record.job_id);
    expect(completed?.status).toBe("succeeded");
    expect(completed?.result).toEqual({ success: true, value: 1 });
  });

  it("should capture failure details", async () => {
    const manager = new JobManager();
    const record = manager.start("trace", 1001, async () => {
      throw new Error("boom");
    });
    const completed = await manager.wait(record.job_id);
    expect(completed?.status).toBe("failed");
    expect(completed?.error).toEqual({ type: "Error", message: "boom" });
  });

  it("should cancel running job", async () => {
    const manager = new JobManager();
    const record = manager.start("watch", 1001, async () => {
      await sleep(100);
      return { shouldNotWin: true };
    });
    expect(manager.cancel(record.job_id)).toBe(true);
    const canceled = manager.get(record.job_id);
    expect(canceled?.status).toBe("canceled");
  });

  it("should not cancel terminal job", async () => {
    const manager = new JobManager();
    const record = manager.start("trace", 1001, async () => ({ ok: true }));
    await manager.wait(record.job_id);
    expect(manager.cancel(record.job_id)).toBe(false);
  });

  it("should return isolated snapshots from get and list", async () => {
    const manager = new JobManager();
    const record = manager.start("trace", 1001, async () => ({ nested: { value: 1 } }));
    await manager.wait(record.job_id);

    const one = manager.get(record.job_id)!;
    const list = manager.list();
    (one.result as { nested: { value: number } }).nested.value = 2;
    (list[0].result as { nested: { value: number } }).nested.value = 3;

    const fresh = manager.get(record.job_id)!;
    expect((fresh.result as { nested: { value: number } }).nested.value).toBe(1);
  });

  it("should prune expired jobs", async () => {
    let now = 0;
    const manager = new JobManager({ retentionSeconds: 1, clock: () => now });
    const record = manager.start("trace", 1001, async () => ({ ok: true }));
    await manager.wait(record.job_id);
    now = 2;
    expect(manager.pruneExpired()).toBe(1);
    expect(manager.get(record.job_id)).toBeNull();
  });
});
