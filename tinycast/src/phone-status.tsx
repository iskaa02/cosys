import { Action, ActionPanel, Color, Icon, List } from "@raycast/api";
import { useEffect, useState } from "react";
import { hotspotLabel, networkLabel, readSnapshot, runCommand, Snapshot } from "./cosys";

function batteryIcon(s: Snapshot) {
  if (s.charging) return { source: Icon.BatteryCharging, tintColor: Color.Green };
  if (s.battery >= 0 && s.battery < 20) return { source: Icon.Battery, tintColor: Color.Red };
  return { source: Icon.Battery };
}

function ago(iso: string): string {
  const s = Math.max(0, Math.round((Date.now() - new Date(iso).getTime()) / 1000));
  if (s < 60) return "just now";
  if (s < 3600) return `${Math.round(s / 60)} min ago`;
  if (s < 86400) return `${Math.round(s / 3600)} h ago`;
  return new Date(iso).toLocaleDateString();
}

export default function Command() {
  const [snap, setSnap] = useState<Snapshot | null | undefined>(undefined);

  useEffect(() => {
    setSnap(readSnapshot());
    const t = setInterval(() => setSnap(readSnapshot()), 2000);
    return () => clearInterval(t);
  }, []);

  if (snap === undefined) return <List isLoading />;
  if (!snap || !snap.paired) {
    return (
      <List>
        <List.EmptyView
          icon={Icon.Mobile}
          title={snap ? "No phone paired" : "Cosys isn't running"}
          description="Open Cosys from the menu bar and choose Pair Phone."
          actions={
            <ActionPanel>
              <Action title="Pair Phone" icon={Icon.Link} onAction={() => runCommand("pair")} />
            </ActionPanel>
          }
        />
      </List>
    );
  }

  const actions = (
    <ActionPanel>
      {snap.macOnHotspot ? (
        <Action title="Turn Off Phone Hotspot" icon={Icon.WifiDisabled} onAction={() => runCommand("hotspot-off")} />
      ) : (
        <Action title="Connect via Phone Hotspot" icon={Icon.Wifi} onAction={() => runCommand("hotspot")} />
      )}
      <Action title="Send Clipboard to Phone" icon={Icon.Clipboard} shortcut={{ modifiers: ["cmd"], key: "c" }} onAction={() => runCommand("send-clipboard")} />
      <Action title="Ring Phone" icon={Icon.SpeakerOn} shortcut={{ modifiers: ["cmd"], key: "r" }} onAction={() => runCommand("ring")} />
    </ActionPanel>
  );

  const connected = snap.connected;
  const tag = connected ? undefined : { tag: { value: "Offline", color: Color.SecondaryText } };

  return (
    <List navigationTitle={snap.name}>
      <List.Section title={snap.name} subtitle={connected ? `Connected over ${snap.transport ?? "Wi-Fi"}` : `Last seen ${ago(snap.updated)}`}>
        <List.Item
          title="Battery"
          icon={batteryIcon(snap)}
          subtitle={snap.charging ? "Charging" : undefined}
          accessories={[{ text: snap.battery >= 0 ? `${snap.battery}%` : "–" }, ...(tag ? [tag] : [])]}
          actions={actions}
        />
        <List.Item
          title="Network"
          icon={snap.net === "wifi" ? Icon.Wifi : Icon.Signal3}
          subtitle={networkLabel(snap)}
          accessories={[{ text: snap.signal >= 0 ? `${"▮".repeat(snap.signal)}${"▯".repeat(4 - snap.signal)}` : "–" }]}
          actions={actions}
        />
        <List.Item
          title="Hotspot"
          icon={{ source: Icon.Wifi, tintColor: snap.hotspot === "on" ? Color.Green : undefined }}
          subtitle={hotspotLabel(snap)}
          accessories={snap.macOnHotspot ? [{ tag: { value: "This Mac is on it", color: Color.Green } }] : []}
          actions={actions}
        />
      </List.Section>
    </List>
  );
}
