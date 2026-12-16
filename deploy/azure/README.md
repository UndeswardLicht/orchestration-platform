# Production on Azure (alternative)

**The production host is on Google Cloud** ([deploy/gcp/](../gcp/README.md)). This folder creates the
identical server on Azure, for anyone who runs LTP there. This README covers only what is specific to Azure —
step 1 (create the VM), stop/start and removal. Everything from step 2 on is the same on every cloud:
[deploy/server/README.md](../server/README.md).

## Before you start

- An Azure subscription and the [Azure CLI](https://learn.microsoft.com/cli/azure/install-azure-cli), signed
  in with `az login`.
- Admin rights on the GitHub repository (secrets, variables, package visibility).

**Size and cost.** `create-vm.sh` uses `Standard_B4ms` (4 vCPU, 16 GB): the recommended host for the
platform with 2 workers and the Demo Target ([resources](../../containerization/resources.md)). Set
`AZ_VM_SIZE=Standard_B2ms` (2 vCPU, 8 GB) for the smallest one that works. Check the current prices in the
Azure portal for the region you choose. Stop the VM (`az vm deallocate`) when nobody needs it: a stopped
VM costs only its disk.

## 1 · Create the VM

```sh
az login
AZ_DNS_LABEL=ltp-<something-unique> bash deploy/azure/create-vm.sh
```

It creates a resource group with the VM, a static public IP with an Azure DNS name and a network security
group open on 22, 80 and 443; the VM's first boot runs [`../server/cloud-init.yml`](../server/cloud-init.yml).
The script prints the address (`https://<label>.westeurope.cloudapp.azure.com`) and the values for the GitHub
secrets. It creates the deploy key pair `~/.ssh/ltp_deploy` if it does not exist; GitHub Actions signs in with
it. Optional settings (region, size, user, disk) are listed at the top of the script.

The Azure DNS name is enough for HTTPS: Caddy gets a Let's Encrypt certificate for it on the first start.
Use it as `<host>` (and as `DEPLOY_HOST`) in the [server README](../server/README.md#2--let-the-vm-pull-the-images),
which continues with step 2.

## Operating it

| Task | Command |
|---|---|
| Stop / start the VM (from your machine) | `az vm deallocate -g ltp-production -n ltp-vm` / `az vm start -g ltp-production -n ltp-vm` |
| Remove everything | `az group delete -n ltp-production` |

Everything on the server itself: [server README](../server/README.md#operating-it).
