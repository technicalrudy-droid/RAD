fn main() {
    println!("cargo:rerun-if-changed=packaging/rad.ico");
    #[cfg(target_os = "windows")]
    {
        let mut res = winresource::WindowsResource::new();
        res.set_icon("packaging/rad.ico");
        res.set("ProductName", "RAD");
        res.set("FileDescription", "RAD");
        res.set("InternalName", "RAD");
        res.set("OriginalFilename", "RAD.exe");
        res.set("CompanyName", "RAD");
        if let Err(err) = res.compile() {
            println!("cargo:warning=winresource skipped: {err}");
        }
    }
}
