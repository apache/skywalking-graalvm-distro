# Licensed to the Apache Software Foundation (ASF) under one or more
# contributor license agreements.  See the NOTICE file distributed with
# this work for additional information regarding copyright ownership.
# The ASF licenses this file to You under the Apache License, Version 2.0
# (the "License"); you may not use this file except in compliance with
# the License.  You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.


# Records the containers oap and oap2 as two running pods, and leaves for them their uids and what a pod reaches the API
# server with: the token of a service account
export KUBECONFIG=/kubernetes/kubeconfig.yaml
sed 's/127\.0\.0\.1/kubernetes/' /kubernetes/admin.yaml >$KUBECONFIG
kubectl create clusterrolebinding oap --clusterrole=view --serviceaccount=default:default
token=$(kubectl create token default)
cat >/kubernetes/oap.yaml <<END
apiVersion: v1
kind: Config
clusters: [{name: kubernetes, cluster: {server: "https://kubernetes:6443", insecure-skip-tls-verify: true}}]
users: [{name: oap, user: {token: $token}}]
contexts: [{name: oap, context: {cluster: kubernetes, user: oap, namespace: default}}]
current-context: oap
END
for pod in oap:172.30.253.11 oap2:172.30.253.12; do
    name=${pod%%:*}
    kubectl create -f - <<END
apiVersion: v1
kind: Pod
metadata: {name: $name, labels: {app: oap}}
spec:
  schedulerName: none
  containers: [{name: oap, image: oap}]
END
    kubectl patch pod "$name" --subresource=status --type=merge -p "{\"status\": {\"phase\": \"Running\",
        \"podIP\": \"${pod#*:}\", \"conditions\": [{\"type\": \"Ready\", \"status\": \"True\"}],
        \"containerStatuses\": [{\"name\": \"oap\", \"ready\": true, \"restartCount\": 0, \"image\": \"oap\", \"imageID\": \"\"}]}}"
    kubectl get pod "$name" -o 'jsonpath={.metadata.uid}' >"/kubernetes/$name.uid"
done
