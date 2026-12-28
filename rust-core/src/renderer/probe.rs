//! Runtime Vulkan 1.1 device probe & automatic GPU backend selector.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum GpuBackend {
    Vulkan11,
    Gles30,
    CpuFallback,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct GpuProbeReport {
    pub selected_backend: GpuBackend,
    pub vulkan_available: bool,
    pub vulkan_device_name: String,
    pub vulkan_api_version: String,
    pub has_compute_queue: bool,
    pub max_image_dim: u32,
    pub is_software_adapter: bool,
    pub score: i32,
    pub reason: String,
}

fn score_device_name(name: &str, api_minor: u32, has_compute: bool, is_cpu: bool) -> (i32, String) {
    if is_cpu {
        return (10, "Software Vulkan renderer detected; preferring OpenGL ES 3.0 hardware path".to_string());
    }
    if !has_compute || api_minor < 1 {
        return (20, "Vulkan device lacks compute queue or 1.1 support; using OpenGL ES 3.0".to_string());
    }
    let lower = name.to_lowercase();
    let mut score = 80;
    let mut note = "Hardware Vulkan 1.1 compute GPU".to_string();

    if lower.contains("adreno") {
        score = 95;
        note = "Qualcomm Adreno hardware Vulkan 1.1 selected".to_string();
    } else if lower.contains("immortalis") || lower.contains("mali-g7") || lower.contains("mali-g9") {
        score = 90;
        note = "ARM Immortalis/Valhall hardware Vulkan 1.1 selected".to_string();
    } else if lower.contains("xclipse") {
        score = 88;
        note = "Samsung Xclipse hardware Vulkan 1.1 selected".to_string();
    } else if lower.contains("powervr") {
        // Older PowerVR Vulkan drivers are occasionally unstable under compute transitions.
        score = 50;
        note = "PowerVR quirk table: preferring OpenGL ES 3.0 for stability".to_string();
    } else if lower.contains("swiftshader") || lower.contains("llvmpipe") {
        score = 15;
        note = "Software rasterizer detected; falling back to OpenGL ES 3.0".to_string();
    }
    (score, note)
}

pub fn probe_gpu_backend() -> GpuProbeReport {
    let loaded = unsafe { ash::Entry::load() };
    let Ok(entry) = loaded else {
        return GpuProbeReport {
            selected_backend: GpuBackend::Gles30,
            vulkan_available: false,
            vulkan_device_name: "None".to_string(),
            vulkan_api_version: "Unavailable".to_string(),
            has_compute_queue: false,
            max_image_dim: 0,
            is_software_adapter: false,
            score: 0,
            reason: "libvulkan.so unavailable; using OpenGL ES 3.0".to_string(),
        };
    };

    let app_name = c"LibreCut";
    let app_info = ash::vk::ApplicationInfo::default()
        .application_name(app_name)
        .api_version(ash::vk::API_VERSION_1_1);
    let create_info = ash::vk::InstanceCreateInfo::default().application_info(&app_info);

    let instance = unsafe { entry.create_instance(&create_info, None) };
    let Ok(instance) = instance else {
        return GpuProbeReport {
            selected_backend: GpuBackend::Gles30,
            vulkan_available: false,
            vulkan_device_name: "None".to_string(),
            vulkan_api_version: "Init failed".to_string(),
            has_compute_queue: false,
            max_image_dim: 0,
            is_software_adapter: false,
            score: 0,
            reason: "Vulkan instance creation failed; using OpenGL ES 3.0".to_string(),
        };
    };

    let report = unsafe {
        let devices = instance.enumerate_physical_devices().unwrap_or_default();
        let mut best: Option<GpuProbeReport> = None;

        for pd in devices {
            let props = instance.get_physical_device_properties(pd);
            let qfs = instance.get_physical_device_queue_family_properties(pd);
            let has_compute = qfs
                .iter()
                .any(|q| q.queue_flags.contains(ash::vk::QueueFlags::COMPUTE));
            let major = ash::vk::api_version_major(props.api_version);
            let minor = ash::vk::api_version_minor(props.api_version);
            let name = props
                .device_name_as_c_str()
                .map(|c| c.to_string_lossy().into_owned())
                .unwrap_or_else(|_| "Unknown GPU".to_string());
            let is_cpu = props.device_type == ash::vk::PhysicalDeviceType::CPU;
            let (score, reason) = score_device_name(&name, if major > 1 { 3 } else { minor }, has_compute, is_cpu);
            let selected_backend = if score >= 70 {
                GpuBackend::Vulkan11
            } else {
                GpuBackend::Gles30
            };
            let cand = GpuProbeReport {
                selected_backend,
                vulkan_available: true,
                vulkan_device_name: name,
                vulkan_api_version: format!("{}.{}.{}", major, minor, ash::vk::api_version_patch(props.api_version)),
                has_compute_queue: has_compute,
                max_image_dim: props.limits.max_image_dimension2_d,
                is_software_adapter: is_cpu,
                score,
                reason,
            };
            if best.as_ref().map(|b| cand.score > b.score).unwrap_or(true) {
                best = Some(cand);
            }
        }
        instance.destroy_instance(None);
        best
    };

    report.unwrap_or(GpuProbeReport {
        selected_backend: GpuBackend::Gles30,
        vulkan_available: false,
        vulkan_device_name: "None".to_string(),
        vulkan_api_version: "0.0.0".to_string(),
        has_compute_queue: false,
        max_image_dim: 0,
        is_software_adapter: false,
        score: 0,
        reason: "No Vulkan physical devices found; using OpenGL ES 3.0".to_string(),
    })
}
