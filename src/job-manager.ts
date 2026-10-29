import crypto from "node:crypto";

import { JobRecord } from "./models";

const TERMINAL_STATUSES = new Set(["succeeded", "failed", "canceled"]);

export class JobManager {
  private retentionSeconds: number;
  private clock: () => number;
  private records = new Map<string, JobRecord>();
  private tasks = new Map<string, Promise<void>>();
  private expiresAt = new Map<string, number>();

  constructor(options?: { retentionSeconds?: number; clock?: () => number }) {
    this.retentionSeconds = options?.retentionSeconds ?? 300.0;
    this.clock = options?.clock ?? (() => Date.now() / 1000);
  }

  start(commandId: string, targetPid: number, runJob: () => Promise<Record<string, unknown>>): JobRecord {
    const jobId = `job_${crypto.randomUUID().replace(/-/g, "")}`;
    const initial: JobRecord = {
      job_id: jobId,
      command_id: String(commandId),
      target_pid: Number(targetPid),
      status: "running",
      result: null,
      error: null,
    };
    this.records.set(jobId, initial);
    const task = (async () => {
      try {
        const result = await runJob();
        this.finishSuccess(jobId, result);
      } catch (error) {
        this.finishFailure(jobId, error);
      }
    })();
    this.tasks.set(jobId, task);
    return structuredClone(initial);
  }

  get(jobId: string): JobRecord | null {
    const record = this.records.get(jobId);
    return record ? structuredClone(record) : null;
  }

  list(): JobRecord[] {
    return [...this.records.values()].map((record) => structuredClone(record));
  }

  cancel(jobId: string): boolean {
    const record = this.records.get(jobId);
    if (!record || TERMINAL_STATUSES.has(record.status)) {
      return false;
    }
    this.records.set(jobId, {
      ...record,
      status: "canceled",
      result: null,
      error: null,
    });
    this.expiresAt.set(jobId, this.clock() + this.retentionSeconds);
    return true;
  }

  pruneExpired(): number {
    const now = this.clock();
    const expiredJobIds: string[] = [];
    for (const [jobId, expiresAt] of this.expiresAt.entries()) {
      if (expiresAt > now) {
        continue;
      }
      expiredJobIds.push(jobId);
    }
    for (const jobId of expiredJobIds) {
      this.expiresAt.delete(jobId);
      this.records.delete(jobId);
      this.tasks.delete(jobId);
    }
    return expiredJobIds.length;
  }

  async wait(jobId: string, timeoutSeconds?: number): Promise<JobRecord | null> {
    const task = this.tasks.get(jobId);
    if (task) {
      if (timeoutSeconds == null) {
        await task;
      } else {
        await Promise.race([
          task,
          new Promise<void>((resolve) => {
            setTimeout(resolve, timeoutSeconds * 1000);
          }),
        ]);
      }
    }
    return this.get(jobId);
  }

  private finishSuccess(jobId: string, result: Record<string, unknown>): void {
    const record = this.records.get(jobId);
    if (!record || record.status === "canceled") {
      return;
    }
    this.records.set(jobId, {
      ...record,
      status: "succeeded",
      result: structuredClone(result),
      error: null,
    });
    this.expiresAt.set(jobId, this.clock() + this.retentionSeconds);
  }

  private finishFailure(jobId: string, error: unknown): void {
    const record = this.records.get(jobId);
    if (!record || record.status === "canceled") {
      return;
    }
    this.records.set(jobId, {
      ...record,
      status: "failed",
      result: null,
      error: {
        type: error instanceof Error ? error.name : typeof error,
        message: error instanceof Error ? error.message : String(error),
      },
    });
    this.expiresAt.set(jobId, this.clock() + this.retentionSeconds);
  }
}
