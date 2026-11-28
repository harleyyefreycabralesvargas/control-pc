// IPs del PC para el QR: IPv4 no internas, excepto 169.254.x.x (link-local).
"use strict";
const os = require("os");

function ipsLocales() {
  const r = [];
  for (const lista of Object.values(os.networkInterfaces())) {
    for (const i of lista || []) {
      if (i.family !== "IPv4" || i.internal) continue;
      if (i.address.startsWith("169.254.")) continue;
      if (!r.includes(i.address)) r.push(i.address);
    }
  }
  return r;
}

module.exports = { ipsLocales };
