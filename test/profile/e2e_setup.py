#!/usr/bin/env python3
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
"""Prints the compose file that adds the traffic to the setup of an e2e case, for record.sh.

  e2e_setup.py <docker-compose.yml here> <the case's compose file>, both as `docker compose config --format json` prints them

The traffic goes into the network of the case's OAP, the services that run OAP_IMAGE. OAP_CPUSET is for these,
STORAGE_CPUSET for all others of the case.
"""
import json
import os
import sys


def main():
    here, case = (json.load(open(path)) for path in sys.argv[1:3])
    services, image = case["services"], os.environ["OAP_IMAGE"]
    oaps = sorted(name for name, service in services.items() if service.get("image") == image)
    if not oaps:
        sys.exit(f"no service of the e2e case runs {image}: its compose file has to take the image from OAP_IMAGE")
    if "traffic" in services:
        sys.exit("the e2e case has a service named traffic, which is the name of the one to add")
    # Its paths are whole here, where those of a second compose file would start at the first one's directory
    traffic = here["services"]["traffic"]
    # record.sh waits for the OAP, whatever its name
    traffic.pop("depends_on", None)
    traffic["networks"] = {name: None for name in services[oaps[0]].get("networks") or ["default"]}
    traffic["environment"]["OAP_HOST"] = oaps[0]
    pinned = {name: os.environ.get("OAP_CPUSET" if name in oaps else "STORAGE_CPUSET") for name in services}
    json.dump({"services": {**{name: {"cpuset": cpus} for name, cpus in pinned.items() if cpus}, "traffic": traffic}},
              sys.stdout, indent=2)


if __name__ == "__main__":
    main()
