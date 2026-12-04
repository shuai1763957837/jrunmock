export class JmError extends Error {}

export class EnvironmentError extends JmError {}

export class ProcessDiscoveryError extends JmError {}

/** Error carrying a stable machine-readable error_code and suggested next actions for CLI output. */
export class CodedError extends Error {
  readonly errorCode: string;
  readonly suggestedNextActions: string[];

  constructor(message: string, errorCode: string, suggestedNextActions: string[] = []) {
    super(message);
    this.name = "CodedError";
    this.errorCode = errorCode;
    this.suggestedNextActions = suggestedNextActions;
  }
}
