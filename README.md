# APS Alfresco Status Extension

Extension Activiti pour APS : **3 JavaDelegate** qui mettent à jour `natran:status`
sur le document de `bpm_package`, via l'**API REST Alfresco Content Services v1**,
en tant que **compte de service**.

Remplace la tâche système `AlfrescoPutMetadataActivityBehavior` qui posait problème.

## Les 3 delegates (valeurs statiques)

| Bean Spring | Service task BPMN | Écrit `natran:status` |
|---|---|---|
| `setStatusAValiderDelegate` | `setStatusAValider` | `A valider` |
| `setStatusValideDelegate`   | `setStatusValide`   | `Validé` |
| `setStatusRejeteDelegate`   | `setStatusRejete`   | `Rejeté` |

Les valeurs sont **accentuées** pour respecter la contrainte `natran:statusList`.
Logique commune dans `AbstractUpdateStatusDelegate` ; chaque sous-classe ne fait que
fournir sa valeur via `getStatusValue()`. Un hook `afterStatusUpdate()` est prévu pour
**enrichir** chaque transition plus tard (versioning, déplacement, notification...).

## Structure

```
aps-alfresco-status-ext/
├── pom.xml
├── README.md
├── .gitignore
├── process-definition/                       # à importer dans APS
│   └── Validation_Revision_Document_bpmn20.xml
└── src/main/
    ├── java/com/activiti/extension/bean/
    │   ├── AlfrescoRestClient.java            # auth ticket + PUT REST (compte service)
    │   ├── AbstractUpdateStatusDelegate.java  # base : nodeId + appel ACS + hook
    │   ├── SetStatusAValiderDelegate.java     # "A valider"
    │   ├── SetStatusValideDelegate.java       # "Validé"
    │   └── SetStatusRejeteDelegate.java       # "Rejeté"
    └── resources/
        └── activiti-app.properties.sample     # URL ACS + credentials compte service
```

---

## 1. Aligner les versions

Dans `pom.xml`, vérifie que les versions correspondent à ton APS (d'après ton log :
Activiti `8.1.7`, Spring `6.2.12`, app-logic `25.3.0`). Sinon, regarde les JAR de :

```
tomcat/webapps/activiti-app/WEB-INF/lib/
```

## 2. Rendre `activiti-app-logic` disponible pour Maven

Artifact Hyland, **absent de Maven Central**. Installe-le en local depuis ton APS :

```bash
mvn install:install-file \
  -Dfile=tomcat/webapps/activiti-app/WEB-INF/lib/activiti-app-logic-25.3.0.jar \
  -DgroupId=com.activiti -DartifactId=activiti-app-logic \
  -Dversion=25.3.0 -Dpackaging=jar
```

Trouver quel JAR contient `RelatedContentService` / `RelatedContent` :

```bash
cd tomcat/webapps/activiti-app/WEB-INF/lib/
for j in *.jar; do unzip -l "$j" | grep -q RelatedContentService && echo "RelatedContentService -> $j"; done
for j in *.jar; do unzip -l "$j" | grep -q "domain/runtime/RelatedContent" && echo "RelatedContent -> $j"; done
```

Installe aussi ces JAR si différents et ajoute-les au `pom.xml` (scope `provided`).

## 3. Build

```bash
mvn clean package      # -> target/aps-alfresco-status-ext.jar
```

## 4. Déploiement dans APS

```bash
cp target/aps-alfresco-status-ext.jar tomcat/webapps/activiti-app/WEB-INF/lib/
```

Ajoute les lignes de `src/main/resources/activiti-app.properties.sample` à ton
`activiti-app.properties` réel, avec la **vraie URL ACS** et le mot de passe du
compte de service. Redémarre Tomcat.

### Scan des beans `com.activiti.extension`

Convention APS : le package `com.activiti.extension` est component-scanné.
**Si les beans ne sont pas trouvés au démarrage**, dépose
`tomcat/webapps/activiti-app/WEB-INF/classes/META-INF/activiti-app/activiti-custom-context.xml` :

```xml
<?xml version="1.0" encoding="UTF-8"?>
<beans xmlns="http://www.springframework.org/schema/beans"
       xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
       xmlns:context="http://www.springframework.org/schema/context"
       xsi:schemaLocation="
         http://www.springframework.org/schema/beans http://www.springframework.org/schema/beans/spring-beans.xsd
         http://www.springframework.org/schema/context http://www.springframework.org/schema/context/spring-context.xsd">
    <context:component-scan base-package="com.activiti.extension"/>
</beans>
```

## 5. Le BPMN (déjà câblé)

`process-definition/Validation_Revision_Document_bpmn20.xml` est déjà câblé :

```xml
<serviceTask id="setStatusValide" activiti:delegateExpression="${setStatusValideDelegate}" .../>
```

Import dans APS via **App Designer > Processes > Import process** (extension
`.bpmn20.xml` obligatoire). Importe aussi les 2 formulaires et réassocie-les
(start = `form_lancement_wf`, validation = `form_validation`) — récupère leurs
`id` réels et reporte-les dans le BPMN si besoin.

Routing : le radio `statusValue` du formulaire de validation alimente la gateway
(`${statusValue == 'Validé'}`). La valeur écrite dans ACS vient des delegates
(statique), indépendante du routing.

## 6. Tests — de bas en haut

### a) Valider l'appel ACS en curl (LE test clé)

```bash
# 1. ticket (compte de service)
TICKET=$(curl -s -X POST \
  "https://alfresco.fr/alfresco/api/-default-/public/authentication/versions/1/tickets" \
  -H "Content-Type: application/json" \
  -d '{"userId":"svc-aps","password":"********"}' \
  | sed -n 's/.*"id":"\([^"]*\)".*/\1/p')
echo "ticket=$TICKET"

# 2. update (remplace <UUID>)
curl -s -X PUT \
  "https://alfresco.fr/alfresco/api/-default-/public/alfresco/versions/1/nodes/<UUID>" \
  -u "$TICKET:" -H "Content-Type: application/json" \
  -d '{"properties":{"natran:status":"Validé"}}'
```

- **200** → OK.
- **400/409** → valeur hors contrainte `natran:statusList` (accents !).
- **403** → compte de service sans droit d'écriture.
- **401** → credentials/ticket invalides.
- **Connection refused** → mauvaise URL/port (= ton erreur initiale `localhost:8080`).

### b) Premier run du workflow

Logs : la ligne `RelatedContent: source=... sourceId=... name=...` confirme le format
du nodeId. Si `extractUuid()` ne renvoie pas le bon id, adapte-le.

---

## Architecture

```
Validation (radio statusValue: Validé/Rejeté)  ──> gateway ${statusValue == 'Validé'}
                                                         │
   setStatusAValiderDelegate ─┐                          ├─ Validé → setStatusValideDelegate
   setStatusValideDelegate    ├─ extends ────────────────┤
   setStatusRejeteDelegate   ─┘  AbstractUpdateStatusDelegate
                                        │ nodeId depuis bpm_package (RelatedContentService)
                                        ▼
                                 AlfrescoRestClient (compte service, ticket)
                                        ▼
                                 ACS REST API v1 : PUT /nodes/{id}
```

## Prochaines étapes (enrichissement)

Surcharger `afterStatusUpdate(execution, nodeId, status)` dans une sous-classe pour
ajouter par transition : création de version majeure, déplacement vers /Archives,
notification, etc.
