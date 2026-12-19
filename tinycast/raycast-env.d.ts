/// <reference types="@raycast/api">

/* 🚧 🚧 🚧
 * This file is auto-generated from the extension's manifest.
 * Do not modify manually. Instead, update the `package.json` file.
 * 🚧 🚧 🚧 */

/* eslint-disable @typescript-eslint/ban-types */

type ExtensionPreferences = {}

/** Preferences accessible in all the extension's commands */
declare type Preferences = ExtensionPreferences

declare namespace Preferences {
  /** Preferences accessible in the `phone-status` command */
  export type PhoneStatus = ExtensionPreferences & {}
  /** Preferences accessible in the `connect-hotspot` command */
  export type ConnectHotspot = ExtensionPreferences & {}
  /** Preferences accessible in the `hotspot-off` command */
  export type HotspotOff = ExtensionPreferences & {}
  /** Preferences accessible in the `send-clipboard` command */
  export type SendClipboard = ExtensionPreferences & {}
  /** Preferences accessible in the `ring-phone` command */
  export type RingPhone = ExtensionPreferences & {}
}

declare namespace Arguments {
  /** Arguments passed to the `phone-status` command */
  export type PhoneStatus = {}
  /** Arguments passed to the `connect-hotspot` command */
  export type ConnectHotspot = {}
  /** Arguments passed to the `hotspot-off` command */
  export type HotspotOff = {}
  /** Arguments passed to the `send-clipboard` command */
  export type SendClipboard = {}
  /** Arguments passed to the `ring-phone` command */
  export type RingPhone = {}
}

