import { showHUD } from "@raycast/api";
import { requireConnected, runCommand } from "./cosys";

export default async function Command() {
  const s = await requireConnected();
  if (!s) return;
  await runCommand("send-clipboard?quiet=1");
  await showHUD(`Clipboard sent to ${s!.name}`);
}
