import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
import paper_final_budget as budgets
from paper_continuous_binding import checked_binding, check_frontend, previous_binding, publish


class ServiceBindingTest(unittest.TestCase):
    image = "sha256:" + "a"*64
    jar = "b"*64
    seal = "c"*64

    def setUp(self):
        self.backend = {"State":{"Status":"created"}, "Id":"d"*64,"Image":self.image,
                        "Config":{"Hostname":"d"*12},"HostConfig":{"Privileged":False,"CapAdd":[],
                        "PublishAllPorts":False,"PortBindings":{}}}

    def bind(self):
        return checked_binding(self.backend,self.image,self.jar,self.seal)

    def test_binds_stopped_container_and_release(self):
        self.assertEqual(self.bind(),dict(container="d"*12,registrationSeal=self.seal,
                image=self.image,jarSha256=self.jar,scope="PERSONAL_LOCAL_DERIVED_FILLS"))

    def test_running_container_rejected(self):
        self.backend["State"]["Status"]="running"
        with self.assertRaises(SystemExit): self.bind()

    def test_exposed_container_rejected(self):
        self.backend["HostConfig"]["PortBindings"]={"8080/tcp":[{"HostIp":"0.0.0.0"}]}
        with self.assertRaises(SystemExit): self.bind()

    def test_image_change_rejected(self):
        self.backend["Image"]="sha256:"+"e"*64
        with self.assertRaises(SystemExit): self.bind()


class ReleaseHandoffTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.directory = Path(temp.name).resolve()
        self.path = self.directory / "continuous" / "service-binding.json"
        self.path.parent.mkdir()
        self.front = "sha256:" + "f"*64
        self.old = dict(registrationSeal="1"*64, image="sha256:"+"2"*64, jarSha256="3"*64,
                        container="4"*12, scope="PERSONAL_LOCAL_DERIVED_FILLS")
        self.before = json.dumps(self.old, sort_keys=True).encode()
        self.path.write_bytes(self.before)
        self.new = dict(self.old, image="sha256:"+"5"*64, jarSha256="6"*64, container="7"*12)
        self.plan = dict(previous=previous_binding(self.path, self.new), binding=self.new,
                         frontendImage=self.front, controls={"budget":"8"*64})
        self.digest = budgets.digest(budgets.canonical(self.plan))

    def test_replaces_only_active_binding_and_preserves_old_bytes(self):
        publish(self.path, self.plan, self.digest, lambda: self.plan)
        self.assertEqual(json.loads(self.path.read_bytes()), self.new)
        receipt = self.directory / f"reviewed-service-{self.digest}.json"
        self.assertEqual(json.loads(receipt.read_bytes())["previous"].encode(), self.before)
        with self.assertRaises(SystemExit):
            previous_binding(self.path, self.new)

    def test_wrong_frontend_and_public_ports_denied(self):
        host = {"HostIp":"127.0.0.1", "HostPort":"18820"}
        front = {"Image":self.front, "Mounts":[], "State":{"Health":{"Status":"healthy"}},
                 "HostConfig":{"PortBindings":{"8080/tcp":[host]}}}
        check_frontend(front, self.front)
        with self.assertRaises(SystemExit):
            check_frontend(front, self.old["image"])
        host["HostIp"] = "0.0.0.0"
        with self.assertRaises(SystemExit):
            check_frontend(front, self.front)

    def test_approval_covers_jar_images_controls_and_previous_binding(self):
        for changed in (dict(frontendImage=self.old["image"]), dict(previous=None), dict(controls={}),
                        dict(binding=dict(self.new, jarSha256="0"*64)), dict(binding=self.old)):
            with self.subTest(field=next(iter(changed))), self.assertRaises(SystemExit):
                publish(self.path, dict(self.plan, **changed), self.digest, lambda: self.plan)
        self.assertEqual(self.path.read_bytes(), self.before)

    def test_new_backend_and_same_registration_required(self):
        for changed in (dict(container=self.old["container"]), dict(registrationSeal="0"*64), dict(scope="OTHER")):
            with self.subTest(field=next(iter(changed))), self.assertRaises(SystemExit):
                previous_binding(self.path, dict(self.new, **changed))

    def test_race_before_publish_leaves_binding_unchanged(self):
        with self.assertRaises(SystemExit):
            publish(self.path, self.plan, self.digest, lambda: dict(self.plan, frontendId="changed"))
        self.assertEqual(self.path.read_bytes(), self.before)
        self.assertEqual(list(self.path.parent.iterdir()), [self.path])

    def test_failed_rename_retains_previous_binding_then_retry_succeeds(self):
        with patch("paper_continuous_binding.os.replace", side_effect=PermissionError), self.assertRaises(PermissionError):
            publish(self.path, self.plan, self.digest, lambda: self.plan)
        self.assertEqual(self.path.read_bytes(), self.before)
        publish(self.path, self.plan, self.digest, lambda: self.plan)
        self.assertEqual(json.loads(self.path.read_bytes()), self.new)
