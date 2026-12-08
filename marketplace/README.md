# WMS Marketplace

A site of its own, apart from any WMS, where R&D sees the change requests of every customer environment and their final
summaries, as each environment's App Builder wrote them.

- `backend/`: Spring Boot. Its administrators, the customer environments it reads, and what it read from them. It reads
  each environment's `/api/marketplace/changes` with that environment's `WMS_MARKETPLACE_KEY`, every 15 minutes and when
  asked, and only ever reads.
- `frontend/`: React. Sign in, customer environments, each one's change requests, a change request's summary, and the
  administrators.

## Running it here

```
cd marketplace/backend && ./mvnw spring-boot:run      # http://localhost:8070, H2 under marketplace/backend/data/
cd marketplace/frontend && npm ci && npm run dev      # http://localhost:5174
```

The first administrator can be made from this computer without a key. To read a WMS running here, start it with
`WMS_MARKETPLACE_KEY` set (at least 20 characters) and add it as `http://localhost:8080` with that key.

Deploying: see [DEPLOY.md](../DEPLOY.md#the-marketplace-wms-marketplace).
