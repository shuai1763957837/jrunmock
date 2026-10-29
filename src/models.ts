export interface EnvironmentStatus {
  java_path?: string | null;
  jps_path?: string | null;
  javac_path?: string | null;
  missing: string[];
}

export interface JavaProcess {
  pid: number;
  main_class: string;
  raw_line: string;
}

export interface BaseResult {
  success: boolean;
  message: string;
  data?: Record<string, unknown>;
}

export interface ErrorResult {
  success: false;
  message: string;
  exit_code: number;
  error_type: string;
  error_code: string;
  category: string;
  retryable: boolean;
  suggested_next_actions: string[];
  details: Record<string, unknown>;
}

export interface JobRecord {
  job_id: string;
  command_id: string;
  target_pid: number;
  status: string;
  result?: Record<string, unknown> | null;
  error?: Record<string, unknown> | null;
}
