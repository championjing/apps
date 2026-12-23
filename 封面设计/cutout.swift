import Foundation
import Vision
import CoreImage
import AppKit

guard CommandLine.arguments.count >= 3 else {
    FileHandle.standardError.write("usage: cutout <in> <out>\n".data(using: .utf8)!)
    exit(1)
}
let inURL = URL(fileURLWithPath: CommandLine.arguments[1])
let outURL = URL(fileURLWithPath: CommandLine.arguments[2])

guard let ciImage = CIImage(contentsOf: inURL, options: [.applyOrientationProperty: true]) else {
    FileHandle.standardError.write("cannot read image\n".data(using: .utf8)!)
    exit(2)
}

let request = VNGenerateForegroundInstanceMaskRequest()
let handler = VNImageRequestHandler(ciImage: ciImage, options: [:])
do {
    try handler.perform([request])
} catch {
    FileHandle.standardError.write("vision failed: \(error)\n".data(using: .utf8)!)
    exit(3)
}
guard let result = request.results?.first, !result.allInstances.isEmpty else {
    FileHandle.standardError.write("no foreground subject\n".data(using: .utf8)!)
    exit(4)
}
do {
    let mask = try result.generateScaledMaskForImage(forInstances: result.allInstances, from: handler)
    let maskImage = CIImage(cvPixelBuffer: mask)
    let clear = CIImage(color: .clear).cropped(to: ciImage.extent)
    let blend = CIFilter(name: "CIBlendWithMask", parameters: [
        kCIInputImageKey: ciImage,
        kCIInputBackgroundImageKey: clear,
        kCIInputMaskImageKey: maskImage
    ])!.outputImage!.cropped(to: ciImage.extent)
    let ctx = CIContext()
    guard let cg = ctx.createCGImage(blend, from: ciImage.extent) else { exit(5) }
    let rep = NSBitmapImageRep(cgImage: cg)
    guard let data = rep.representation(using: .png, properties: [:]) else { exit(6) }
    try data.write(to: outURL)
} catch {
    FileHandle.standardError.write("mask failed: \(error)\n".data(using: .utf8)!)
    exit(7)
}
