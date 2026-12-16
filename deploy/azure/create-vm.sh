#!/usr/bin/env bash
# Creates the production VM of LTP on Azure with the Azure CLI (deploy/azure/README.md). The production host
# in use is on Google Cloud (deploy/gcp/); this script is the alternative and creates the same server.
#
#   az login
#   AZ_DNS_LABEL=ltp-<something-unique> bash deploy/azure/create-vm.sh
#
# What it creates, all in one resource group (delete everything again with: az group delete -n <group>):
#   - an Ubuntu 24.04 LTS VM, SSH key sign-in only (no password)
#   - a static public IP with the DNS name <label>.<location>.cloudapp.azure.com: Caddy gets a Let's Encrypt
#     certificate for it, so no domain has to be bought
#   - a network security group that lets in SSH (22), HTTP (80, redirects and certificate checks) and HTTPS (443)
#   - cloud-init (../server/cloud-init.yml) installs Docker and clones the repository on the first boot
#
# Settings (environment variables):
#   AZ_DNS_LABEL       required; DNS label of the public IP, unique in the region (lower case, digits, -)
#   AZ_RESOURCE_GROUP  default ltp-production
#   AZ_LOCATION        default westeurope
#   AZ_VM_NAME         default ltp-vm
#   AZ_VM_SIZE         default Standard_B4ms (4 vCPU, 16 GB): the recommended host for the demo profile
#                      (containerization/resources.md); Standard_B2ms (2 vCPU, 8 GB) is the smallest that works
#   AZ_DISK_GB         default 64
#   DEPLOY_USER        default deploy; the Linux user CD signs in as (GitHub secret DEPLOY_USER)
#   SSH_PUBLIC_KEY     default ~/.ssh/ltp_deploy.pub; created with its private key if missing. The private key
#                      becomes the GitHub secret DEPLOY_SSH_KEY
#   REPO_URL           default https://github.com/UndeswardLicht/orchestration-platform.git
set -euo pipefail

: "${AZ_DNS_LABEL:?Set AZ_DNS_LABEL, e.g. AZ_DNS_LABEL=ltp-demo-42}"
AZ_RESOURCE_GROUP="${AZ_RESOURCE_GROUP:-ltp-production}"
AZ_LOCATION="${AZ_LOCATION:-westeurope}"
AZ_VM_NAME="${AZ_VM_NAME:-ltp-vm}"
AZ_VM_SIZE="${AZ_VM_SIZE:-Standard_B4ms}"
AZ_DISK_GB="${AZ_DISK_GB:-64}"
DEPLOY_USER="${DEPLOY_USER:-deploy}"
SSH_PUBLIC_KEY="${SSH_PUBLIC_KEY:-$HOME/.ssh/ltp_deploy.pub}"
REPO_URL="${REPO_URL:-https://github.com/UndeswardLicht/orchestration-platform.git}"

HERE="$(cd "$(dirname "$0")" && pwd)"
FQDN="$AZ_DNS_LABEL.$AZ_LOCATION.cloudapp.azure.com"

if [[ ! "$AZ_DNS_LABEL" =~ ^[a-z][a-z0-9-]{1,61}[a-z0-9]$ ]]; then
    echo "AZ_DNS_LABEL must be 3-63 characters: lower-case letters, digits and -, starting with a letter" >&2
    exit 1
fi

if [ ! -f "$SSH_PUBLIC_KEY" ]; then
    echo "Creating the deploy key pair ${SSH_PUBLIC_KEY%.pub} (no passphrase: GitHub Actions uses it)"
    ssh-keygen -t ed25519 -N "" -C "ltp-deploy" -f "${SSH_PUBLIC_KEY%.pub}"
fi

# cloud-init with this repository, user and key filled in; kept only for the az call
CLOUD_INIT="$(mktemp)"
trap 'rm -f "$CLOUD_INIT"' EXIT
PUBLIC_KEY="$(tr -d '\r\n' < "$SSH_PUBLIC_KEY")"
sed -e "s|__DEPLOY_USER__|$DEPLOY_USER|g" -e "s|__REPO_URL__|$REPO_URL|g" -e "s|__SSH_PUBLIC_KEY__|$PUBLIC_KEY|g" \
    "$HERE/../server/cloud-init.yml" > "$CLOUD_INIT"

echo "== Resource group $AZ_RESOURCE_GROUP in $AZ_LOCATION"
az group create --name "$AZ_RESOURCE_GROUP" --location "$AZ_LOCATION" --output none

echo "== VM $AZ_VM_NAME ($AZ_VM_SIZE, Ubuntu 24.04, $AZ_DISK_GB GB disk)"
az vm create \
    --resource-group "$AZ_RESOURCE_GROUP" \
    --name "$AZ_VM_NAME" \
    --image Ubuntu2404 \
    --size "$AZ_VM_SIZE" \
    --os-disk-size-gb "$AZ_DISK_GB" \
    --admin-username "$DEPLOY_USER" \
    --ssh-key-values "$SSH_PUBLIC_KEY" \
    --authentication-type ssh \
    --public-ip-sku Standard \
    --public-ip-address-allocation static \
    --public-ip-address-dns-name "$AZ_DNS_LABEL" \
    --nsg-rule SSH \
    --custom-data "$CLOUD_INIT" \
    --output none

echo "== Open HTTP and HTTPS"
az vm open-port --resource-group "$AZ_RESOURCE_GROUP" --name "$AZ_VM_NAME" --port 80,443 --priority 1010 --output none

cat <<EOF

Done. The VM installs Docker and clones the repository now (about 3 minutes; check with
  ssh -i ${SSH_PUBLIC_KEY%.pub} $DEPLOY_USER@$FQDN cloud-init status --wait
).

Address:        https://$FQDN
GitHub secrets: DEPLOY_HOST=$FQDN  DEPLOY_USER=$DEPLOY_USER  DEPLOY_SSH_KEY=<contents of ${SSH_PUBLIC_KEY%.pub}>
GitHub variable: LTP_PUBLIC_URL=https://$FQDN

Next: deploy/server/README.md, step 2 (let the VM pull the images).
EOF
